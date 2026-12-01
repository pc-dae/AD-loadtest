package io.github.pcdae.adloadtest.controller.store;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.GeneratedValue;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.serde.annotation.Serdeable;

/**
 * A domain controller's or load generator's resource use over a run's steady state.
 *
 * <p>A row of {@code run_resource_metric}, written by {@code RunStore} from {@code ResourceMetrics} when
 * a run ends. {@code host} is the DC's host name, the Samba container or pod name, or the worker's
 * Prometheus instance; {@code value} is an average, peak or minimum depending on the metric.
 */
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

    /** {@code scope} values: a domain controller, or a load generator. */
    public static final String DC = "dc";
    public static final String WORKER = "worker";
}
