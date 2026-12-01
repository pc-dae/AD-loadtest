package io.github.pcdae.adloadtest.controller;

import io.micronaut.runtime.Micronaut;

/**
 * AD load test controller: the Java backend that manages test configurations and runs, orchestrates
 * the JMeter load generators, stores run metadata and results in PostgreSQL and serves the React UI.
 *
 * <p>The flow of a run: {@code api.ApiController} receives the request and validates it into a
 * {@code runs.RunRequest}; {@code runs.RunManager} starts JMeter, locally or driving remote JMeter servers,
 * and follows its console for live progress; when JMeter exits, {@code runs.RunStore} parses the results
 * with {@code runs.RunResults}, captures DC and load-generator resource use from Prometheus with
 * {@code metrics.ResourceMetrics} and stores everything in PostgreSQL ({@code store}). {@code api.RunViews}
 * turns the stored rows into run history, run detail and comparisons.
 */
public final class Application {

    private Application() {
    }

    /** Starts Micronaut: the HTTP server, the database connection pool and the Flyway migrations. */
    public static void main(String[] args) {
        Micronaut.run(Application.class, args);
    }
}
