package io.github.pcdae.adloadtest.controller.runs;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.github.pcdae.adloadtest.controller.ControllerConfig;
import io.github.pcdae.adloadtest.controller.metrics.ResourceMetrics;
import io.github.pcdae.adloadtest.controller.store.RunResourceMetricRepository;
import io.github.pcdae.adloadtest.controller.store.RunTransaction;
import io.github.pcdae.adloadtest.controller.store.RunTransactionRepository;
import io.github.pcdae.adloadtest.controller.store.TestRun;
import io.github.pcdae.adloadtest.controller.store.TestRunRepository;
import io.micronaut.context.event.StartupEvent;
import io.micronaut.runtime.event.annotation.EventListener;
import jakarta.inject.Singleton;

/**
 * Keeps the PostgreSQL record of runs: configuration when a run starts, then its outcome, per-transaction
 * results and DC/worker resource use when it ends. Result folders created outside the controller (the
 * command line, or before this database existed) are imported at start-up and when the history is read.
 */
@Singleton
public class RunStore {

    private static final Logger LOG = LoggerFactory.getLogger(RunStore.class);
    private static final Pattern RUN_ID = Pattern.compile("[A-Za-z0-9._-]+");

    private final ControllerConfig config;
    private final TestRunRepository runs;
    private final RunTransactionRepository transactions;
    private final RunResourceMetricRepository resources;
    private final RunResults results;
    private final ResourceMetrics metrics;

    public RunStore(ControllerConfig config, TestRunRepository runs, RunTransactionRepository transactions,
                    RunResourceMetricRepository resources, RunResults results, ResourceMetrics metrics) {
        this.config = config;
        this.runs = runs;
        this.transactions = transactions;
        this.resources = resources;
        this.results = results;
        this.metrics = metrics;
    }

    void started(String id, RunRequest request, Instant startedAt) {
        runs.save(new TestRun(id, request.label(), request.profile(), "web", request.toMap(), TestRun.RUNNING,
                startedAt, null, null, false, null, null, null, null, null, null, null, null, false));
    }

    void stopping(String id) {
        runs.updateStatus(id, TestRun.RUNNING, true);
    }

    /** Records the outcome from the run's results folder. Never throws: the run has ended either way. */
    void finished(String id, int rampupSeconds, Instant endedAt, Integer exitCode, boolean stopRequested) {
        String status = stopRequested ? TestRun.STOPPED : exitCode != null && exitCode == 0 ? TestRun.COMPLETED : TestRun.FAILED;
        try {
            record(id, rampupSeconds, status, endedAt, exitCode, stopRequested);
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not record the results of run {}", id, e);
            runs.updateOutcome(id, status, endedAt, exitCode, stopRequested,
                    null, null, null, null, null, null, null, null, RunResults.hasReport(runDir(id)));
        }
    }

    private void record(String id, int rampupSeconds, String status, Instant endedAt, Integer exitCode,
                        boolean stopRequested) throws IOException {
        Path dir = runDir(id);
        List<RunTransaction> rows = results.transactions(dir, id);
        transactions.deleteByRunId(id);
        transactions.saveAll(rows);
        RunTransaction total = rows.stream().filter(t -> t.name().equals("Total")).findFirst().orElse(null);
        RunResults.SampleWindow window = RunResults.sampleWindow(dir);
        Long steadyStart = window == null ? null : RunResults.steadyStart(window, rampupSeconds);
        runs.updateOutcome(id, status, endedAt, exitCode, stopRequested,
                total == null ? null : total.samples(), total == null ? null : total.errors(),
                total == null ? null : total.errorPct(), total == null ? null : total.throughput(),
                total == null ? null : total.meanMs(),
                window == null ? null : window.firstMs(), window == null ? null : window.lastMs(), steadyStart,
                RunResults.hasReport(dir));
        if (window != null && metrics.enabled()) {
            try {
                resources.deleteByRunId(id);
                resources.saveAll(metrics.capture(id, steadyStart, window.lastMs()));
            } catch (IOException e) {
                LOG.warn("Could not capture resource metrics for run {}: {}", id, e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private Path runDir(String id) {
        return config.resultsPath().resolve(id);
    }

    @EventListener
    void onStartup(StartupEvent event) {
        importResultFolders();
    }

    /** Adds result folders the database doesn't know about yet. */
    public synchronized void importResultFolders() {
        Path root = config.resultsPath();
        if (!Files.isDirectory(root)) {
            return;
        }
        try (Stream<Path> dirs = Files.list(root)) {
            for (Path dir : dirs.filter(Files::isDirectory).toList()) {
                String id = dir.getFileName().toString();
                if (RUN_ID.matcher(id).matches() && Files.exists(dir.resolve("results.jtl")) && !runs.existsById(id)) {
                    importFolder(id, dir);
                }
            }
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not import result folders from {}", root, e);
        }
    }

    /** run.properties holds strings; keep numbers and booleans typed like a new run's settings. */
    private static Object typed(String value) {
        if (value.equals("true") || value.equals("false")) {
            return Boolean.valueOf(value);
        }
        try {
            return value.matches("-?\\d+") ? (Object) Long.valueOf(value) : (Object) Double.valueOf(value);
        } catch (NumberFormatException e) {
            return value;
        }
    }

    private void importFolder(String id, Path dir) throws IOException {
        // Runs from earlier controller versions left their settings in run.properties.
        Map<String, Object> settings = new LinkedHashMap<>();
        Path meta = dir.resolve("run.properties");
        if (Files.exists(meta)) {
            Properties p = new Properties();
            try (Reader r = Files.newBufferedReader(meta)) {
                p.load(r);
            }
            p.stringPropertyNames().stream().filter(k -> !k.startsWith("total.") && !k.endsWith("At")
                            && !k.equals("exitCode") && !k.equals("stopRequested"))
                    .sorted().forEach(k -> settings.put(k, typed(p.getProperty(k))));
        }
        RunResults.SampleWindow window = RunResults.sampleWindow(dir);
        Instant started = window != null ? Instant.ofEpochMilli(window.firstMs())
                : Files.readAttributes(dir, BasicFileAttributes.class).creationTime().toInstant();
        Instant ended = window != null ? Instant.ofEpochMilli(window.lastMs()) : started;
        String label = String.valueOf(settings.getOrDefault("label", ""));
        runs.save(new TestRun(id, label, (String) settings.get("profile"), meta.toFile().exists() ? "web" : "cli",
                settings, TestRun.RUNNING, started, null, null, false,
                null, null, null, null, null, null, null, null, false));
        record(id, Integer.parseInt(String.valueOf(settings.getOrDefault("rampup", "0"))), TestRun.COMPLETED, ended, null, false);
        LOG.info("Imported run {} from its results folder", id);
    }
}
