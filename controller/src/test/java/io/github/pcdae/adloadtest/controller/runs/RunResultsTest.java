package io.github.pcdae.adloadtest.controller.runs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import io.github.pcdae.adloadtest.controller.store.RunTransaction;
import io.micronaut.json.JsonMapper;

/**
 * Parsing of a results folder, using the small sample in src/test/resources/runs/sample: per-transaction
 * statistics from report/statistics.json, and the sample window and steady state from results.jtl.
 */
class RunResultsTest {

    private static final Path RUN = Path.of("src/test/resources/runs/sample");

    @Test
    void readsPerTransactionStatisticsFromTheReport() throws Exception {
        List<RunTransaction> rows = new RunResults(JsonMapper.createDefault()).transactions(RUN, "r1");
        Map<String, RunTransaction> byName = rows.stream().collect(Collectors.toMap(RunTransaction::name, t -> t));
        RunTransaction total = byName.get("Total");
        assertEquals(300L, total.samples());
        assertEquals(3L, total.errors());
        assertEquals(40.0, total.p90Ms());
        assertEquals(60.0, total.p95Ms());
        assertEquals(120.0, total.p99Ms());
        assertEquals("r1", byName.get("LDAP bind").runId());
    }

    @Test
    void sampleWindowAndSteadyStateComeFromTheResultsFile() throws Exception {
        RunResults.SampleWindow window = RunResults.sampleWindow(RUN);
        assertEquals(1_000_000L, window.firstMs());
        assertEquals(1_030_050L, window.lastMs());
        assertEquals(1_010_000L, RunResults.steadyStart(window, 10));
        // A ramp-up longer than the run falls back to the first sample.
        assertEquals(1_000_000L, RunResults.steadyStart(window, 60));
    }
}
