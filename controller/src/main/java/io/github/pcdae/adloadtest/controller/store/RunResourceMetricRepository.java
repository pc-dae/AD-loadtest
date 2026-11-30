package io.github.pcdae.adloadtest.controller.store;

import java.util.List;

import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.repository.CrudRepository;

@JdbcRepository(dialect = Dialect.POSTGRES)
public interface RunResourceMetricRepository extends CrudRepository<RunResourceMetric, Long> {

    List<RunResourceMetric> findByRunId(String runId);

    void deleteByRunId(String runId);
}
