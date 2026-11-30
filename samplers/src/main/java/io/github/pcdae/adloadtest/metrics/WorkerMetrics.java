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
 */
public final class WorkerMetrics {

    private static final Logger LOG = LoggerFactory.getLogger(WorkerMetrics.class);
    private static HTTPServer server;

    private WorkerMetrics() {
    }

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
