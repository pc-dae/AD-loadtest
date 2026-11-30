package io.github.pcdae.adloadtest.controller.store;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.GeneratedValue;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.serde.annotation.Serdeable;

/** One transaction's results in a run, from the JMeter report; name "Total" covers the whole run. */
@Serdeable
@MappedEntity("run_transaction")
public record RunTransaction(
        @Id @GeneratedValue @Nullable Long id,
        String runId,
        String name,
        @Nullable Long samples,
        @Nullable Long errors,
        @Nullable Double errorPct,
        @Nullable Double throughput,
        @Nullable Double meanMs,
        @Nullable Double medianMs,
        @Nullable Double p90Ms,
        @Nullable Double p95Ms,
        @Nullable Double p99Ms,
        @Nullable Double maxMs) {
}
