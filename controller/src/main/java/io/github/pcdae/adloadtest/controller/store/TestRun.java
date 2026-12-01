package io.github.pcdae.adloadtest.controller.store;

import java.time.Instant;
import java.util.Map;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.data.annotation.TypeDef;
import io.micronaut.data.model.DataType;
import io.micronaut.serde.annotation.Serdeable;

/**
 * A test run: its configuration ({@code settings}, the validated run request) and overall outcome.
 *
 * <p>A row of {@code test_run}. The id is the run's results folder's name; for runs started by the
 * controller it is the start time ({@code yyyyMMdd-HHmmss}, UTC). {@code source} is {@code web} for runs started by the controller and {@code cli}
 * for imported command-line runs. {@code settings} is stored as JSONB. The totals are copied from the
 * report's "Total" row so the history list needs no join. The three times in ms since the epoch are the
 * first sample's start, the last sample's end and the start of the steady state (first sample plus
 * ramp-up), the window over which resource use was measured.
 */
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

    /** {@code status} values. */
    public static final String RUNNING = "running";
    public static final String COMPLETED = "completed";
    public static final String STOPPED = "stopped";
    public static final String FAILED = "failed";
}
