package io.github.pcdae.adloadtest.metrics;

import java.io.IOException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.jmeter.config.Arguments;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.util.JMeterUtils;
import org.apache.jmeter.visualizers.backend.AbstractBackendListenerClient;
import org.apache.jmeter.visualizers.backend.BackendListenerContext;

import io.prometheus.metrics.core.metrics.Counter;
import io.prometheus.metrics.core.metrics.Gauge;
import io.prometheus.metrics.core.metrics.Histogram;
import io.prometheus.metrics.exporter.httpserver.HTTPServer;
import io.prometheus.metrics.model.registry.PrometheusRegistry;

/**
 * JMeter backend listener serving the run's live results for Prometheus to scrape, on {@code port}
 * (default 9270) while the test runs:
 *
 * <ul>
 * <li>{@code adlt_samples_total{transaction,result}}: samples, result ok or ko</li>
 * <li>{@code adlt_errors_total{transaction,code}}: failed samples by response code</li>
 * <li>{@code adlt_response_time_seconds{transaction}}: response-time histogram</li>
 * <li>{@code adlt_threads_active{generator}}: virtual users running on each load generator</li>
 * <li>{@code adlt_run_info{run,label}}: 1 while the run is in progress, for dashboard annotations</li>
 * </ul>
 *
 * In distributed mode JMeter runs listeners in the client, which receives every generator's samples,
 * so one endpoint covers the whole run. The server lingers after the test ends so Prometheus can
 * scrape the final counts.
 *
 * <p>In {@code jmeter/ad-auth.jmx} it is the "Prometheus metrics" Backend Listener at test-plan level.
 * The {@code transaction} label is the sample label, i.e. the sampler name plus any profile suffix set by
 * {@link io.github.pcdae.adloadtest.common.UserProfile}, such as "LDAP bind [heavy]". The pacing steps
 * are ignored samples and never reach the listener. The {@code run} and {@code label} values come from
 * the {@code run.id} and {@code run.label} properties that the controller sets for each run; runs started
 * without them (e.g. {@code make test}) report {@code run="cli"}.
 *
 * <p>A new registry and HTTP server are created for every run, so counters start from zero each time.
 */
public class PrometheusListener extends AbstractBackendListenerClient {

    /** Remote samples' thread names start with the generator's host name, e.g. "gen1-LDAP 1-3". */
    private static final Pattern REMOTE_THREAD = Pattern.compile("^(\\S+)-\\S+ \\d+-\\d+$");
    /** Histogram bucket upper bounds in seconds, from 1 ms to 30 s. */
    private static final double[] BUCKETS = {
        0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30};

    private HTTPServer server;
    private Counter samples;
    private Counter errors;
    private Histogram responseTime;
    private Gauge threads;
    private Gauge runInfo;
    private String runId;
    private String runLabel;
    private long lingerMs;

    @Override
    public Arguments getDefaultParameters() {
        Arguments args = new Arguments();
        args.addArgument("port", "${__P(prometheus.port,9270)}");
        args.addArgument("lingerMs", "${__P(prometheus.lingerMs,7000)}");
        return args;
    }

    /** Registers the metrics, marks the run as in progress and starts the HTTP endpoint. */
    @Override
    public void setupTest(BackendListenerContext context) throws Exception {
        PrometheusRegistry registry = new PrometheusRegistry();
        // Counter names are given without "_total"; the client library appends it when exporting.
        samples = Counter.builder().name("adlt_samples").help("Samples by transaction and result (ok or ko)")
                .labelNames("transaction", "result").register(registry);
        errors = Counter.builder().name("adlt_errors").help("Failed samples by transaction and response code")
                .labelNames("transaction", "code").register(registry);
        // Classic (fixed-bucket) histogram only, so Grafana can use histogram_quantile over _bucket series.
        responseTime = Histogram.builder().name("adlt_response_time_seconds").help("Sample response time")
                .labelNames("transaction").classicOnly().classicUpperBounds(BUCKETS).register(registry);
        threads = Gauge.builder().name("adlt_threads_active").help("Active virtual users per load generator")
                .labelNames("generator").register(registry);
        runInfo = Gauge.builder().name("adlt_run_info").help("1 while the run is in progress")
                .labelNames("run", "label").register(registry);
        runId = JMeterUtils.getPropDefault("run.id", "cli");
        runLabel = JMeterUtils.getPropDefault("run.label", "");
        runInfo.labelValues(runId, runLabel).set(1);
        lingerMs = context.getLongParameter("lingerMs", 7000);
        server = HTTPServer.builder().port(context.getIntParameter("port", 9270)).registry(registry).buildAndStart();
    }

    /** Called by JMeter with batches of sample results; updates the metrics for each one. */
    @Override
    public void handleSampleResults(List<SampleResult> results, BackendListenerContext context) {
        for (SampleResult r : results) {
            String tx = r.getSampleLabel();
            samples.labelValues(tx, r.isSuccessful() ? "ok" : "ko").inc();
            if (!r.isSuccessful()) {
                String code = r.getResponseCode();
                errors.labelValues(tx, code == null || code.isBlank() ? "none" : code).inc();
            }
            responseTime.labelValues(tx).observe(r.getTime() / 1000.0);
            // getAllThreads() is the number of active threads in the JVM that took the sample, so the
            // latest sample from each generator sets that generator's gauge. Local samples have no
            // host prefix and are reported as "local".
            Matcher m = REMOTE_THREAD.matcher(String.valueOf(r.getThreadName()));
            threads.labelValues(m.matches() ? m.group(1) : "local").set(r.getAllThreads());
        }
    }

    /**
     * Marks the run finished, then keeps serving for {@code lingerMs} so Prometheus gets at least one
     * scrape of the final counts before the endpoint closes.
     */
    @Override
    public void teardownTest(BackendListenerContext context) throws Exception {
        runInfo.labelValues(runId, runLabel).set(0);
        threads.clear();
        try {
            Thread.sleep(lingerMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        closeServer();
    }

    private void closeServer() throws IOException {
        if (server != null) {
            server.close();
            server = null;
        }
    }
}
