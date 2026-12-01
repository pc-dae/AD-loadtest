package io.github.pcdae.adloadtest.controller.store;

import java.util.List;

import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.repository.CrudRepository;

/**
 * Data access for {@code run_transaction}. Micronaut Data generates the SQL at compile time from the
 * method names.
 */
@JdbcRepository(dialect = Dialect.POSTGRES)
public interface RunTransactionRepository extends CrudRepository<RunTransaction, Long> {

    List<RunTransaction> findByRunIdOrderByName(String runId);

    /** Clears a run's rows before they are written again (the table is unique on run and name). */
    void deleteByRunId(String runId);
}
