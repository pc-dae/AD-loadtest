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
 *
 * <p>Every metric is queried in every environment; the ones whose series don't exist (for example the
 * Windows counters in the Docker lab) return no data and are left out, so the same list works for
 * Compose, kind and AWS without configuration. Each query is a Prometheus instant query evaluated at the
 * end of the window, using a range selector as long as the window ({@code [$W]}), so
 * {@code avg_over_time}, {@code max_over_time} and {@code rate} cover exactly the steady state.
 */
@Singleton
public class ResourceMetrics {

    /**
     * A PromQL template; {@code $W} is replaced by the window in seconds. Results are grouped by {@code by}.
     * {@code $SECONDS} is replaced by the window length as a plain number, for turning an increase into a rate.
     */
    record Metric(String scope, String name, String unit, String by, String promql) {
    }

    // Label matchers that pick out the Samba DC container: dc1, dc2... in Compose, the "samba" container in Kubernetes.
    private static final String DOCKER_DC = "container_name=~\".*-dc[0-9].*\"";
    private static final String CADVISOR_DC = "job=\"cadvisor\",container=\"samba\"";

    /**
     * What is captured. Averages suit rates and utilisation, maxima suit memory, queues and waiters (the
     * worst moment matters), and the minimum suits available memory.
     */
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
            // A cumulative counter: its rise over the window is the number of timeouts during the run.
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
            // CPU seconds used per second of the window, i.e. the average number of cores busy.
            new Metric(RunResourceMetric.WORKER, "CPU", "cores", "instance",
                    "sum by (instance) (increase(process_cpu_seconds_total{job=\"workers\"}[$W])) / $SECONDS"),
            new Metric(RunResourceMetric.WORKER, "Heap used", "bytes", "instance",
                    "max by (instance) (max_over_time(jvm_memory_used_bytes{job=\"workers\",area=\"heap\"}[$W]))"));

    /**
     * A Windows DC counter from Telegraf ({@code job="dc"}), one value per DC: {@code agg} over time for
     * each series, then {@code agg} across any series of the same host (several instances of a counter).
     */
    private static Metric dc(String name, String unit, String agg, String series) {
        return new Metric(RunResourceMetric.DC, name, unit, "host",
                agg + " by (host) (" + agg + "_over_time(" + series + "{job=\"dc\"}[$W]))");
    }

    private final String prometheusUrl;
    private final JsonMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    /** Takes {@code PROMETHEUS_URL} without trailing slashes, so the API path can be appended. */
    public ResourceMetrics(ControllerConfig config, JsonMapper json) {
        this.prometheusUrl = config.getPrometheusUrl().replaceAll("/+$", "");
        this.json = json;
    }

    /** False when {@code PROMETHEUS_URL} isn't set; runs are then stored without resource use. */
    public boolean enabled() {
        return !prometheusUrl.isEmpty();
    }

    /**
     * Averages (or peaks) over [fromMs, toMs]; metrics with no data are left out.
     *
     * <p>One HTTP request per metric, in sequence. A non-200 response from any of them aborts the capture
     * with an {@link IOException}, and nothing is returned.
     *
     * @param fromMs start of the steady state, ms since the epoch
     * @param toMs end of the last sample, ms since the epoch; the queries are evaluated at this time
     */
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
            // Instant vector: [{"metric": {labels}, "value": [time, "value as a string"]}, ...]
            JsonNode result = json.readValue(response.body(), JsonNode.class).get("data").get("result");
            for (JsonNode series : result.values()) {
                JsonNode host = series.get("metric").get(m.by());
                double value = Double.parseDouble(series.get("value").get(1).getStringValue());
                // Skip series without the grouping label, and NaN from empty windows or division by zero.
                if (host != null && Double.isFinite(value)) {
                    out.add(new RunResourceMetric(null, runId, m.scope(), host.getStringValue(), m.name(), m.unit(), value));
                }
            }
        }
        return out;
    }
}
