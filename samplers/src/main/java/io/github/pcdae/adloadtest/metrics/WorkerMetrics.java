package io.github.pcdae.adloadtest.metrics;

import java.io.IOException;

import org.apache.jmeter.util.JMeterUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.prometheus.metrics.exporter.httpserver.HTTPServer;
import io.prometheus.metrics.instrumentation.jvm.JvmMetrics;
import io.prometheus.metrics.model.registry.PrometheusRegistry;

/**
 * The load generator's own CPU and memory (JVM process metrics) on {@code worker.metrics.port}
 * (default 9271), so a run's results can be checked against generator saturation. Started once per
 * JVM by the first sampler; a JMeter server keeps serving between runs.
 *
 * <p>The caller is {@link io.github.pcdae.adloadtest.common.PacingSampler#setupTest}, the first step of
 * every thread group, so it starts on every JVM that runs samplers: the stand-alone or controller JMeter
 * and each JMeter server. It exports the Prometheus client's standard JVM and process metrics, of which
 * the dashboard and controller use {@code process_cpu_seconds_total} and {@code jvm_memory_used_bytes}.
 * Set {@code worker.metrics.port=0} to turn it off.
 */
public final class WorkerMetrics {

    private static final Logger LOG = LoggerFactory.getLogger(WorkerMetrics.class);
    /** The JVM-wide endpoint; guarded by the class lock. */
    private static HTTPServer server;

    private WorkerMetrics() {
    }

    /** Starts the endpoint if it isn't already running. Safe to call from every thread. */
    public static synchronized void ensureStarted() {
        int port = JMeterUtils.getPropDefault("worker.metrics.port", 9271);
        if (server != null || port <= 0) {
            return;
        }
        PrometheusRegistry registry = new PrometheusRegistry();
        JvmMetrics.builder().register(registry);
        try {
            server = HTTPServer.builder().port(port).registry(registry).buildAndStart();
        } catch (IOException e) {
            // Not fatal: e.g. a second JMeter in the same network namespace.
            LOG.warn("Worker metrics not served on port {}: {}", port, e.getMessage());
            server = null;
        }
    }
}
