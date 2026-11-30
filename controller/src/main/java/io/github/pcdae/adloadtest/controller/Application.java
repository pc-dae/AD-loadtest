package io.github.pcdae.adloadtest.controller;

import io.micronaut.runtime.Micronaut;

/**
 * AD load test controller: the Java backend that manages test configurations and runs, orchestrates
 * the JMeter load generators, stores run metadata and results in PostgreSQL and serves the React UI.
 */
public final class Application {

    private Application() {
    }

    public static void main(String[] args) {
        Micronaut.run(Application.class, args);
    }
}
