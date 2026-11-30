package io.github.pcdae.adloadtest.controller.store;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.GeneratedValue;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.serde.annotation.Serdeable;

/** A domain controller's or load generator's resource use over a run's steady state. */
@Serdeable
@MappedEntity("run_resource_metric")
public record RunResourceMetric(
        @Id @GeneratedValue @Nullable Long id,
        String runId,
        String scope,
        String host,
        String metric,
        String unit,
        double value) {

    public static final String DC = "dc";
    public static final String WORKER = "worker";
}
