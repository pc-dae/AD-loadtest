package io.github.pcdae.adloadtest.controller.runs;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import io.github.pcdae.adloadtest.controller.ControllerConfig;
import jakarta.inject.Singleton;

/**
 * The test orchestrator: runs JMeter as a child process, one run at a time (JMeter's shutdown port is
 * per host), and keeps enough live state to report progress. Each run's configuration and results are
 * recorded in the database by {@link RunStore}.
 *
 * <p>With remote load generators (JMeter servers, {@code REMOTE_HOSTS}) the child process is the JMeter
 * client: it sends the plan and properties to the first {@code generators} servers, collects their
 * samples into one results file and report, and the console summary covers all of them.
 */
@Singleton
public class RunManager {

    private static final DateTimeFormatter RUN_ID = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);
    private static final Pattern SUMMARY = Pattern.compile(
            "summary ([=+])\\s+(\\d+) in (\\S+) =\\s+([\\d.]+)/s Avg:\\s+(\\d+) Min:\\s+(\\d+) Max:\\s+(\\d+) Err:\\s+(\\d+) \\(([\\d.]+)%\\)(?: Active: (\\d+))?");
    private static final int LOG_LINES = 200;
    /** Fixed so the callback ports from the generators are predictable (this and the next few). */
    private static final int CLIENT_RMI_PORT = 60000;

    private final ControllerConfig config;
    private final RunStore store;
    private final String jvmArgs;

    private volatile Run current;

    public RunManager(ControllerConfig config, RunStore store) {
        this.config = config;
        this.store = store;
        String rmiHostname = config.getRmiHostname();
        this.jvmArgs = "-Djava.security.krb5.conf=" + config.krb5ConfOrDefault()
                + " -Djavax.security.auth.useSubjectCredsOnly=true"
                + (rmiHostname.isBlank() ? "" : " -Djava.rmi.server.hostname=" + rmiHostname);
    }

    public List<String> remoteHosts() {
        return config.remoteHostList();
    }

    /** Live state of the current (or last) run in this controller. */
    public final class Run {
        public final String id;
        public final RunRequest request;
        final Instant started = Instant.now();
        final Path dir;
        final Deque<String> log = new ArrayDeque<>();
        volatile Process process;
        volatile Instant ended;
        volatile Integer exitCode;
        volatile boolean stopRequested;
        volatile Map<String, Object> total;
        volatile Map<String, Object> interval;

        Run(String id, RunRequest request) {
            this.id = id;
            this.request = request;
            this.dir = config.resultsPath().resolve(id);
        }

        public boolean running() {
            return ended == null;
        }

        public boolean stopRequested() {
            return stopRequested;
        }

        synchronized void addLog(String line) {
            log.addLast(line);
            while (log.size() > LOG_LINES) {
                log.removeFirst();
            }
        }

        public synchronized List<String> tail(int n) {
            List<String> all = new ArrayList<>(log);
            return all.subList(Math.max(0, all.size() - n), all.size());
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("source", "web");
            m.putAll(request.toMap());
            m.put("startedAt", started.toString());
            m.put("endedAt", ended == null ? null : ended.toString());
            m.put("elapsedSec", Duration.between(started, ended == null ? Instant.now() : ended).toSeconds());
            m.put("exitCode", exitCode);
            m.put("stopRequested", stopRequested);
            m.put("total", total);
            m.put("interval", interval);
            m.put("hasReport", RunResults.hasReport(dir));
            return m;
        }
    }

    public List<String> profiles() throws IOException {
        try (Stream<Path> files = Files.list(config.configPath())) {
            return files.map(p -> p.getFileName().toString())
                    .filter(n -> RunRequest.PROFILE_NAME.matcher(n).matches())
                    .sorted()
                    .toList();
        }
    }

    public synchronized Run start(RunRequest request) throws IOException {
        if (current != null && current.running()) {
            throw new IllegalStateException("Run " + current.id + " is still in progress");
        }
        if (!profiles().contains(request.profile())) {
            throw new IllegalArgumentException("Unknown profile " + request.profile());
        }
        String id = RUN_ID.format(Instant.now());
        Run run = new Run(id, request);
        Files.createDirectories(run.dir);

        String profile = config.configPath().resolve(request.profile()).toString();
        List<String> cmd = new ArrayList<>(List.of(
                config.jmeterHomePath().resolve("bin/jmeter").toString(), "-n",
                "-t", config.configPath().resolve(config.getPlan()).toString(),
                "-q", profile));
        Map<String, String> props = new LinkedHashMap<>(request.jmeterProperties());
        props.put("run.id", id);
        props.put("run.label", request.label());
        props.put("run.title", request.label().isEmpty() ? "Run " + id : "Run " + id + " " + request.label());
        props.forEach((k, v) -> cmd.add("-J" + k + "=" + v));
        if (request.generators() > 0) {
            // Servers only get what is sent with -G: the profile file, then this run's overrides.
            cmd.add("-R" + String.join(",", remoteHosts().subList(0, request.generators())));
            cmd.add("-G" + profile);
            props.forEach((k, v) -> cmd.add("-G" + k + "=" + v));
            cmd.add("-Jserver.rmi.ssl.disable=true");
            cmd.add("-Jclient.rmi.localport=" + CLIENT_RMI_PORT);
        }
        // Console summaries every 5 s drive the live tiles in the UI.
        cmd.add("-Jsummariser.interval=5");
        cmd.addAll(List.of(
                "-l", run.dir.resolve("results.jtl").toString(),
                "-j", run.dir.resolve("jmeter.log").toString(),
                "-e", "-o", run.dir.resolve("report").toString()));

        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true).directory(run.dir.toFile());
        pb.environment().put("JVM_ARGS", jvmArgs);
        store.started(id, request, run.started);
        run.addLog("$ " + String.join(" ", cmd));
        run.process = pb.start();
        current = run;
        Thread.ofVirtual().name("jmeter-" + id).start(() -> pump(run));
        return run;
    }

    private void pump(Run run) {
        try (BufferedReader out = new BufferedReader(new InputStreamReader(run.process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = out.readLine()) != null) {
                run.addLog(line);
                Matcher m = SUMMARY.matcher(line);
                if (m.find()) {
                    Map<String, Object> stats = new LinkedHashMap<>();
                    stats.put("samples", Long.parseLong(m.group(2)));
                    stats.put("window", m.group(3));
                    stats.put("throughput", Double.parseDouble(m.group(4)));
                    stats.put("avgMs", Long.parseLong(m.group(5)));
                    stats.put("minMs", Long.parseLong(m.group(6)));
                    stats.put("maxMs", Long.parseLong(m.group(7)));
                    stats.put("errors", Long.parseLong(m.group(8)));
                    stats.put("errorPct", Double.parseDouble(m.group(9)));
                    if (m.group(10) != null) {
                        stats.put("active", Integer.parseInt(m.group(10)));
                    }
                    if (m.group(1).equals("=")) {
                        run.total = stats;
                    } else {
                        run.interval = stats;
                    }
                }
            }
            run.exitCode = run.process.waitFor();
        } catch (IOException e) {
            run.addLog("controller: lost JMeter output: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            run.addLog("controller: recording results");
            store.finished(run.id, run.request.rampup(), Instant.now(), run.exitCode, run.stopRequested);
            run.ended = Instant.now();
        }
    }

    /** Asks JMeter to finish gracefully; kills it if it hasn't exited within a minute. */
    public synchronized boolean stop() {
        Run run = current;
        if (run == null || !run.running() || run.process == null) {
            return false;
        }
        run.stopRequested = true;
        store.stopping(run.id);
        run.addLog("controller: stop requested");
        try {
            new ProcessBuilder(config.jmeterHomePath().resolve("bin/shutdown.sh").toString())
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException e) {
            run.addLog("controller: shutdown.sh failed (" + e.getMessage() + "), terminating JMeter");
            run.process.destroy();
        }
        Thread.ofVirtual().start(() -> {
            try {
                if (!run.process.waitFor(60, TimeUnit.SECONDS)) {
                    run.addLog("controller: JMeter did not stop in 60 s, killing it");
                    run.process.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        return true;
    }

    public Run current() {
        return current;
    }
}
