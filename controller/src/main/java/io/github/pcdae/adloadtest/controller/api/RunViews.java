package io.github.pcdae.adloadtest.controller.api;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.github.pcdae.adloadtest.controller.store.RunResourceMetric;
import io.github.pcdae.adloadtest.controller.store.RunResourceMetricRepository;
import io.github.pcdae.adloadtest.controller.store.RunTransaction;
import io.github.pcdae.adloadtest.controller.store.RunTransactionRepository;
import io.github.pcdae.adloadtest.controller.store.TestRun;
import io.github.pcdae.adloadtest.controller.store.TestRunRepository;
import jakarta.inject.Singleton;

/**
 * JSON shapes for runs, their results and comparisons, built from the database.
 *
 * <p>Everything here reads stored rows, so history, detail and comparisons work for any run the
 * database holds, long after Prometheus has dropped its data. The maps keep insertion order, which is
 * the order of the fields in the JSON.
 */
@Singleton
public class RunViews {

    private final TestRunRepository runs;
    private final RunTransactionRepository transactions;
    private final RunResourceMetricRepository resources;

    public RunViews(TestRunRepository runs, RunTransactionRepository transactions, RunResourceMetricRepository resources) {
        this.runs = runs;
        this.transactions = transactions;
        this.resources = resources;
    }

    /** Every run, newest first, as summaries without per-transaction rows. */
    public List<Map<String, Object>> history() {
        return runs.findAllOrderByStartedAtDesc().stream().map(RunViews::summary).toList();
    }

    /**
     * A run's summary plus {@code transactions} (one row per transaction, ordered by name) and
     * {@code resources} (scope, host, metric, unit and value per row).
     *
     * @throws IllegalArgumentException for an unknown run id
     */
    public Map<String, Object> detail(String id) {
        TestRun run = find(id);
        Map<String, Object> m = summary(run);
        m.put("transactions", transactions.findByRunIdOrderByName(id).stream().map(RunViews::stats).toList());
        m.put("resources", resources.findByRunId(id).stream().map(r -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("scope", r.scope());
            row.put("host", r.host());
            row.put("metric", r.metric());
            row.put("unit", r.unit());
            row.put("value", r.value());
            return row;
        }).toList());
        return m;
    }

    private TestRun find(String id) {
        return runs.findById(id).orElseThrow(() -> new IllegalArgumentException("Unknown run " + id));
    }

    /**
     * Settings are flattened into the top level, next to the outcome. Outcome fields are put after the
     * settings, so they win over a setting of the same name. {@code total} is null until results exist.
     */
    static Map<String, Object> summary(TestRun r) {
        Map<String, Object> m = new LinkedHashMap<>(r.settings());
        m.put("id", r.id());
        m.put("label", r.label());
        m.put("source", r.source());
        m.put("profile", r.profile());
        m.put("status", r.status());
        m.put("startedAt", r.startedAt().toString());
        m.put("endedAt", r.endedAt() == null ? null : r.endedAt().toString());
        m.put("exitCode", r.exitCode());
        m.put("stopRequested", r.stopRequested());
        m.put("hasReport", r.hasReport());
        Map<String, Object> total = new LinkedHashMap<>();
        total.put("samples", r.samples());
        total.put("errors", r.errors());
        total.put("errorPct", r.errorPct());
        total.put("throughput", r.throughput());
        total.put("avgMs", r.avgMs());
        m.put("total", r.samples() == null ? null : total);
        m.put("firstSampleMs", r.firstSampleMs());
        m.put("lastSampleMs", r.lastSampleMs());
        m.put("windowStartMs", r.windowStartMs());
        return m;
    }

    /** One transaction's figures; response times in ms. */
    private static Map<String, Object> stats(RunTransaction t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("transaction", t.name());
        m.put("samples", t.samples());
        m.put("errors", t.errors());
        m.put("errorPct", t.errorPct());
        m.put("throughput", t.throughput());
        m.put("mean", t.meanMs());
        m.put("median", t.medianMs());
        m.put("p90", t.p90Ms());
        m.put("p95", t.p95Ms());
        m.put("p99", t.p99Ms());
        m.put("max", t.maxMs());
        return m;
    }

    /**
     * Two finished runs side by side, e.g. a baseline and the same load with a security agent on the DCs:
     * per-transaction results, and DC and load-generator resource use over each run's steady state.
     *
     * <p>Transactions are matched by name: "Total" first, then run A's transactions alphabetically, then
     * any that only run B has. A transaction that only one run has gets null on the other side. Resource rows are matched on scope, host and metric and
     * sorted by them. The response carries the raw figures for both sides; the UI works out the change.
     *
     * @throws IllegalArgumentException if either run is unknown
     */
    public Map<String, Object> compare(String a, String b) {
        TestRun runA = find(a);
        TestRun runB = find(b);
        Map<String, RunTransaction> txA = byName(transactions.findByRunIdOrderByName(a));
        Map<String, RunTransaction> txB = byName(transactions.findByRunIdOrderByName(b));
        Set<String> names = new LinkedHashSet<>();
        names.add("Total");
        new TreeSet<>(txA.keySet()).forEach(names::add);
        new TreeSet<>(txB.keySet()).forEach(names::add);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String name : names) {
            if (!txA.containsKey(name) && !txB.containsKey(name)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("transaction", name);
            row.put("a", txA.containsKey(name) ? stats(txA.get(name)) : null);
            row.put("b", txB.containsKey(name) ? stats(txB.get(name)) : null);
            rows.add(row);
        }

        // Keyed by (scope, host, metric) so each row holds both runs' values for the same measurement.
        Map<List<String>, Map<String, Object>> res = new TreeMap<>(Comparator
                .<List<String>, String>comparing(k -> k.get(0)).thenComparing(k -> k.get(1)).thenComparing(k -> k.get(2)));
        for (String side : List.of("a", "b")) {
            for (RunResourceMetric r : resources.findByRunId(side.equals("a") ? a : b)) {
                Map<String, Object> row = res.computeIfAbsent(List.of(r.scope(), r.host(), r.metric()), k -> {
                    Map<String, Object> n = new LinkedHashMap<>();
                    n.put("scope", r.scope());
                    n.put("host", r.host());
                    n.put("metric", r.metric());
                    n.put("unit", r.unit());
                    n.put("a", null);
                    n.put("b", null);
                    return n;
                });
                row.put(side, r.value());
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("a", summary(runA));
        out.put("b", summary(runB));
        out.put("transactions", rows);
        out.put("resources", new ArrayList<>(res.values()));
        return out;
    }

    /** Rows by transaction name; names are unique per run (database constraint), the merge is just a safeguard. */
    private static Map<String, RunTransaction> byName(List<RunTransaction> rows) {
        return rows.stream().filter(Objects::nonNull)
                .collect(Collectors.toMap(RunTransaction::name, Function.identity(), (x, y) -> x, LinkedHashMap::new));
    }
}
