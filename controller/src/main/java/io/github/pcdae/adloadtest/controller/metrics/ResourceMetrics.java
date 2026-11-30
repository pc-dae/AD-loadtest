package io.github.pcdae.adloadtest.controller.metrics;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import io.github.pcdae.adloadtest.controller.ControllerConfig;
import io.github.pcdae.adloadtest.controller.store.RunResourceMetric;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import jakarta.inject.Singleton;

/**
 * Domain controller and load-generator resource use over a time window, from Prometheus. Captured when
 * a run ends and stored with it, so run comparisons don't depend on Prometheus retention.
 *
 * <p>Windows DCs: performance counters served by Telegraf on each DC (job {@code dc}, label {@code host}).
 * Docker lab: the Samba container's CPU and memory from Telegraf's Docker input (job {@code docker}).
 * Kubernetes: the Samba container's CPU and working set from cAdvisor (job {@code cadvisor}, label {@code pod}).
 * Workers: the load generators' JVM process CPU and heap (job {@code workers}).
 */
@Singleton
public class ResourceMetrics {

    /** A PromQL template; {@code $W} is replaced by the window in seconds. Results are grouped by {@code by}. */
    record Metric(String scope, String name, String unit, String by, String promql) {
    }

    private static final String DOCKER_DC = "container_name=~\".*-dc[0-9].*\"";
    private static final String CADVISOR_DC = "job=\"cadvisor\",container=\"samba\"";

    static final List<Metric> METRICS = List.of(
            dc("CPU", "percent", "avg", "win_cpu_Percent_Processor_Time"),
            dc("LSASS CPU", "percent", "avg", "win_proc_Percent_Processor_Time"),
            dc("LSASS working set", "bytes", "max", "win_proc_Working_Set"),
            dc("Available memory", "MB", "min", "win_mem_Available_MBytes"),
            dc("LDAP binds", "/s", "avg", "win_ntds_LDAP_Successful_Binds_persec"),
            dc("LDAP searches", "/s", "avg", "win_ntds_LDAP_Searches_persec"),
            dc("LDAP bind time", "ms", "avg", "win_ntds_LDAP_Bind_Time"),
            dc("Kerberos authentications", "/s", "avg", "win_auth_Kerberos_Authentications"),
            dc("NTLM authentications", "/s", "avg", "win_auth_NTLM_Authentications"),
            dc("ATQ request latency", "ms", "avg", "win_ntds_ATQ_Request_Latency"),
            dc("ATQ queued requests", "", "max", "win_ntds_ATQ_Outstanding_Queued_Requests"),
            dc("Netlogon semaphore waiters", "", "max", "win_netlogon_Semaphore_Waiters"),
            new Metric(RunResourceMetric.DC, "Netlogon semaphore timeouts", "", "host",
                    "max by (host) (max_over_time(win_netlogon_Semaphore_Timeouts{job=\"dc\"}[$W]) - min_over_time(win_netlogon_Semaphore_Timeouts{job=\"dc\"}[$W]))"),
            new Metric(RunResourceMetric.DC, "CPU", "percent", "container_name",
                    "avg by (container_name) (avg_over_time(docker_container_cpu_usage_percent{cpu=\"cpu-total\"," + DOCKER_DC + "}[$W]))"),
            new Metric(RunResourceMetric.DC, "Memory", "bytes", "container_name",
                    "max by (container_name) (max_over_time(docker_container_mem_usage{" + DOCKER_DC + "}[$W]))"),
            new Metric(RunResourceMetric.DC, "CPU", "percent", "pod",
                    "sum by (pod) (rate(container_cpu_usage_seconds_total{" + CADVISOR_DC + "}[$W])) * 100"),
            new Metric(RunResourceMetric.DC, "Memory", "bytes", "pod",
                    "max by (pod) (max_over_time(container_memory_working_set_bytes{" + CADVISOR_DC + "}[$W]))"),
            new Metric(RunResourceMetric.WORKER, "CPU", "cores", "instance",
                    "sum by (instance) (increase(process_cpu_seconds_total{job=\"workers\"}[$W])) / $SECONDS"),
            new Metric(RunResourceMetric.WORKER, "Heap used", "bytes", "instance",
                    "max by (instance) (max_over_time(jvm_memory_used_bytes{job=\"workers\",area=\"heap\"}[$W]))"));

    private static Metric dc(String name, String unit, String agg, String series) {
        return new Metric(RunResourceMetric.DC, name, unit, "host",
                agg + " by (host) (" + agg + "_over_time(" + series + "{job=\"dc\"}[$W]))");
    }

    private final String prometheusUrl;
    private final JsonMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public ResourceMetrics(ControllerConfig config, JsonMapper json) {
        this.prometheusUrl = config.getPrometheusUrl().replaceAll("/+$", "");
        this.json = json;
    }

    public boolean enabled() {
        return !prometheusUrl.isEmpty();
    }

    /** Averages (or peaks) over [fromMs, toMs]; metrics with no data are left out. */
    public List<RunResourceMetric> capture(String runId, long fromMs, long toMs) throws IOException, InterruptedException {
        List<RunResourceMetric> out = new ArrayList<>();
        long seconds = Math.max(1, (toMs - fromMs) / 1000);
        for (Metric m : METRICS) {
            String q = m.promql().replace("$W", seconds + "s").replace("$SECONDS", Long.toString(seconds));
            URI uri = URI.create(prometheusUrl + "/api/v1/query?query=" + URLEncoder.encode(q, StandardCharsets.UTF_8)
                    + "&time=" + (toMs / 1000.0));
            HttpResponse<byte[]> response = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15)).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw new IOException("Prometheus returned " + response.statusCode() + " for " + m.name());
            }
            JsonNode result = json.readValue(response.body(), JsonNode.class).get("data").get("result");
            for (JsonNode series : result.values()) {
                JsonNode host = series.get("metric").get(m.by());
                double value = Double.parseDouble(series.get("value").get(1).getStringValue());
                if (host != null && Double.isFinite(value)) {
                    out.add(new RunResourceMetric(null, runId, m.scope(), host.getStringValue(), m.name(), m.unit(), value));
                }
            }
        }
        return out;
    }
}
