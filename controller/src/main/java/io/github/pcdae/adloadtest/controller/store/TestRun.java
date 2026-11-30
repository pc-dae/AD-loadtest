package io.github.pcdae.adloadtest.controller.store;

import java.time.Instant;
import java.util.Map;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.data.annotation.TypeDef;
import io.micronaut.data.model.DataType;
import io.micronaut.serde.annotation.Serdeable;

/** A test run: its configuration ({@code settings}, the validated run request) and overall outcome. */
@Serdeable
@MappedEntity("test_run")
public record TestRun(
        @Id String id,
        String label,
        @Nullable String profile,
        String source,
        @TypeDef(type = DataType.JSON) Map<String, Object> settings,
        String status,
        Instant startedAt,
        @Nullable Instant endedAt,
        @Nullable Integer exitCode,
        boolean stopRequested,
        @Nullable Long samples,
        @Nullable Long errors,
        @Nullable Double errorPct,
        @Nullable Double throughput,
        @Nullable Double avgMs,
        @Nullable Long firstSampleMs,
        @Nullable Long lastSampleMs,
        @Nullable Long windowStartMs,
        boolean hasReport) {

    public static final String RUNNING = "running";
    public static final String COMPLETED = "completed";
    public static final String STOPPED = "stopped";
    public static final String FAILED = "failed";
}
