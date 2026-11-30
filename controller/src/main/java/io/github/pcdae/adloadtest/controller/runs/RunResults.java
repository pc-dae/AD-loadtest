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

/** Reads a finished run's results folder: the JMeter report's statistics.json and the results.jtl. */
@Singleton
public class RunResults {

    /** First and last sample times (ms since the epoch); last includes the sample's own duration. */
    public record SampleWindow(long firstMs, long lastMs) {
    }

    private final JsonMapper json;

    public RunResults(JsonMapper json) {
        this.json = json;
    }

    public static Path statistics(Path runDir) {
        return runDir.resolve("report/statistics.json");
    }

    public static boolean hasReport(Path runDir) {
        return Files.isRegularFile(runDir.resolve("report/index.html"));
    }

    /** One row per transaction plus "Total"; empty when there is no report. */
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

    private static Double num(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v != null && v.isNumber() ? v.getDoubleValue() : null;
    }

    private static Long longOf(JsonNode node, String field) {
        Double d = num(node, field);
        return d == null ? null : d.longValue();
    }

    /** From the CSV results file (timeStamp and elapsed columns); null when there are no samples. */
    public static SampleWindow sampleWindow(Path runDir) throws IOException {
        Path jtl = runDir.resolve("results.jtl");
        if (!Files.isRegularFile(jtl)) {
            return null;
        }
        long first = Long.MAX_VALUE;
        long last = 0;
        try (BufferedReader r = Files.newBufferedReader(jtl, StandardCharsets.UTF_8)) {
            String header = r.readLine();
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

    /** Steady state: from the end of ramp-up to the last sample. */
    public static long steadyStart(SampleWindow window, long rampupSeconds) {
        long start = window.firstMs() + rampupSeconds * 1000;
        return start < window.lastMs() ? start : window.firstMs();
    }
}
