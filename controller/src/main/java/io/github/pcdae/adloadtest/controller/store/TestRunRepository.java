package io.github.pcdae.adloadtest.controller.store;

import java.time.Instant;
import java.util.List;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.repository.CrudRepository;

/**
 * Data access for {@code test_run}. Micronaut Data generates the SQL at compile time from the method
 * names: the {@code update} methods set the named columns on the row whose {@code @Id} matches.
 */
@JdbcRepository(dialect = Dialect.POSTGRES)
public interface TestRunRepository extends CrudRepository<TestRun, String> {

    List<TestRun> findAllOrderByStartedAtDesc();

    /** Used to flag a stop request while the run is still going. */
    void updateStatus(@Id String id, String status, boolean stopRequested);

    /** Writes the outcome when a run ends: status, exit code, totals, sample window and report flag. */
    void updateOutcome(@Id String id, String status, @Nullable Instant endedAt, @Nullable Integer exitCode,
                       boolean stopRequested, @Nullable Long samples, @Nullable Long errors, @Nullable Double errorPct,
                       @Nullable Double throughput, @Nullable Double avgMs, @Nullable Long firstSampleMs,
                       @Nullable Long lastSampleMs, @Nullable Long windowStartMs, boolean hasReport);
}
