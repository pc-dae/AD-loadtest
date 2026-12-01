package io.github.pcdae.adloadtest.controller.runs;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.github.pcdae.adloadtest.controller.store.RunTransaction;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import jakarta.inject.Singleton;

/**
 * Reads a finished run's results folder: the JMeter report's statistics.json and the results.jtl.
 *
 * <p>A results folder ({@code <results-dir>/<run id>/}) holds {@code results.jtl} (one CSV line per
 * sample), {@code jmeter.log} and {@code report/}, the HTML dashboard JMeter generates at the end of the
 * run with {@code -e -o}. {@link RunStore} uses this class when a run ends, and when it imports folders
 * from command-line runs. Statistics come from the report rather than being recomputed, so the stored
 * numbers (including exact percentiles) are the same as those in the HTML report.
 */
@Singleton
public class RunResults {

    /** First and last sample times (ms since the epoch); last includes the sample's own duration. */
    public record SampleWindow(long firstMs, long lastMs) {
    }

    private final JsonMapper json;

    public RunResults(JsonMapper json) {
        this.json = json;
    }

    /** The report's per-transaction summary, the JSON behind its statistics table. */
    public static Path statistics(Path runDir) {
        return runDir.resolve("report/statistics.json");
    }

    /** Whether JMeter generated the HTML report; the UI only links to reports that exist. */
    public static boolean hasReport(Path runDir) {
        return Files.isRegularFile(runDir.resolve("report/index.html"));
    }

    /**
     * One row per transaction plus "Total"; empty when there is no report.
     *
     * <p>statistics.json is an object keyed by transaction name (sampler label); each value holds
     * {@code sampleCount}, {@code errorCount}, {@code errorPct}, {@code throughput} and response times in ms.
     */
    public List<RunTransaction> transactions(Path runDir, String runId) throws IOException {
        Path statistics = statistics(runDir);
        if (!Files.isRegularFile(statistics)) {
            return List.of();
        }
        JsonNode root = json.readValue(Files.readAllBytes(statistics), JsonNode.class);
        List<RunTransaction> rows = new ArrayList<>();
        for (Map.Entry<String, JsonNode> e : root.entries()) {
            JsonNode s = e.getValue();
            rows.add(new RunTransaction(null, runId, e.getKey(),
                    longOf(s, "sampleCount"), longOf(s, "errorCount"), num(s, "errorPct"), num(s, "throughput"),
                    num(s, "meanResTime"), num(s, "medianResTime"),
                    // The report's default percentiles: pct1 = 90th, pct2 = 95th, pct3 = 99th.
                    num(s, "pct1ResTime"), num(s, "pct2ResTime"), num(s, "pct3ResTime"), num(s, "maxResTime")));
        }
        return rows;
    }

    /** A numeric field, or null if it is missing or not a number. */
    private static Double num(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v != null && v.isNumber() ? v.getDoubleValue() : null;
    }

    private static Long longOf(JsonNode node, String field) {
        Double d = num(node, field);
        return d == null ? null : d.longValue();
    }

    /**
     * From the CSV results file (timeStamp and elapsed columns); null when there are no samples.
     *
     * <p>Only the first two columns are read, and the file is streamed, because a long run's results.jtl
     * can hold millions of lines. Lines aren't in start-time order (a sample is written when it finishes,
     * and remote generators' samples interleave), so the window is the earliest start and the latest end
     * over all lines rather than the first and last lines.
     */
    public static SampleWindow sampleWindow(Path runDir) throws IOException {
        Path jtl = runDir.resolve("results.jtl");
        if (!Files.isRegularFile(jtl)) {
            return null;
        }
        long first = Long.MAX_VALUE;
        long last = 0;
        try (BufferedReader r = Files.newBufferedReader(jtl, StandardCharsets.UTF_8)) {
            String header = r.readLine();
            // Needs the CSV format with a header, as JMeter writes by default; XML results aren't supported.
            if (header == null || !header.startsWith("timeStamp,elapsed,")) {
                return null;
            }
            String line;
            while ((line = r.readLine()) != null) {
                int c1 = line.indexOf(',');
                int c2 = c1 < 0 ? -1 : line.indexOf(',', c1 + 1);
                if (c2 < 0) {
                    continue;
                }
                try {
                    long ts = Long.parseLong(line.substring(0, c1));
                    long elapsed = Long.parseLong(line.substring(c1 + 1, c2));
                    first = Math.min(first, ts);
                    last = Math.max(last, ts + elapsed);
                } catch (NumberFormatException ignored) {
                    // A continuation line of a multi-line response message.
                }
            }
        }
        return last > 0 ? new SampleWindow(first, last) : null;
    }

    /**
     * Steady state: from the end of ramp-up to the last sample. Resource use is averaged over this part
     * only, so ramp-up doesn't dilute the comparison. Falls back to the first sample when ramp-up is as
     * long as the run.
     */
    public static long steadyStart(SampleWindow window, long rampupSeconds) {
        long start = window.firstMs() + rampupSeconds * 1000;
        return start < window.lastMs() ? start : window.firstMs();
    }
}
