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
 *
 * <p>Lifecycle of a run: {@link #start} builds the command line from the {@link RunRequest}, records the
 * run as {@code running} and starts JMeter; a virtual thread ({@code pump}) reads JMeter's console, keeps
 * the last lines for the UI and parses the summariser lines into live totals; when the process exits the
 * same thread asks {@code RunStore.finished} to parse and store the results, and only then marks the run
 * as ended, so a new run cannot start while the previous one is still being recorded. {@link #stop}
 * asks JMeter to shut down gracefully.
 *
 * <p>Concurrency: {@code start} and {@code stop} are {@code synchronized}; the run's live fields are
 * {@code volatile} because the pump thread writes them while HTTP request threads read them.
 */
@Singleton
public class RunManager {

    /** Run ids are the UTC start time, which also names the run's results folder. */
    private static final DateTimeFormatter RUN_ID = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);
    /**
     * JMeter's summariser console line, for example
     * {@code summary +    150 in 00:00:05 =   30.0/s Avg:    12 Min:     3 Max:    80 Err:     0 (0.00%) Active: 10 Started: 10 Finished: 0}.
     * Group 1 is {@code +} for the last interval or {@code =} for the run so far; then samples, window,
     * throughput, average, minimum and maximum (ms), errors, error percentage and, when present, active threads.
     */
    private static final Pattern SUMMARY = Pattern.compile(
            "summary ([=+])\\s+(\\d+) in (\\S+) =\\s+([\\d.]+)/s Avg:\\s+(\\d+) Min:\\s+(\\d+) Max:\\s+(\\d+) Err:\\s+(\\d+) \\(([\\d.]+)%\\)(?: Active: (\\d+))?");
    /** Console lines kept in memory per run; the API returns the last 40. */
    private static final int LOG_LINES = 200;
    /** Fixed so the callback ports from the generators are predictable (this and the next few). */
    private static final int CLIENT_RMI_PORT = 60000;

    private final ControllerConfig config;
    private final RunStore store;
    private final String jvmArgs;

    /** The current run, or the last one once it has ended; null until the first run since start-up. */
    private volatile Run current;

    /**
     * Builds the JVM options for JMeter once: the Kerberos configuration the samplers use, GSS-API taking
     * credentials from the JAAS subject, and the RMI host name the JMeter servers call back on.
     */
    public RunManager(ControllerConfig config, RunStore store) {
        this.config = config;
        this.store = store;
        String rmiHostname = config.getRmiHostname();
        this.jvmArgs = "-Djava.security.krb5.conf=" + config.krb5ConfOrDefault()
                + " -Djavax.security.auth.useSubjectCredsOnly=true"
                + (rmiHostname.isBlank() ? "" : " -Djava.rmi.server.hostname=" + rmiHostname);
    }

    /** JMeter servers available as load generators ({@code REMOTE_HOSTS}); empty when JMeter runs locally. */
    public List<String> remoteHosts() {
        return config.remoteHostList();
    }

    /**
     * Live state of the current (or last) run in this controller. Only kept in memory: history comes from
     * the database, and this object only adds the live summary and console tail while the run is going.
     */
    public final class Run {
        public final String id;
        public final RunRequest request;
        final Instant started = Instant.now();
        final Path dir;
        /** Ring buffer of the last {@code LOG_LINES} console lines; guarded by this object's monitor. */
        final Deque<String> log = new ArrayDeque<>();
        volatile Process process;
        volatile Instant ended;
        volatile Integer exitCode;
        volatile boolean stopRequested;
        /** Latest {@code summary =} line: the run so far. Replaced, never mutated, so readers see a whole map. */
        volatile Map<String, Object> total;
        /** Latest {@code summary +} line: the last summariser interval (5 s). */
        volatile Map<String, Object> interval;

        Run(String id, RunRequest request) {
            this.id = id;
            this.request = request;
            this.dir = config.resultsPath().resolve(id);
        }

        /** True until JMeter has exited and the results have been recorded. */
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

        /** The last {@code n} console lines, copied so the caller can't see later changes. */
        public synchronized List<String> tail(int n) {
            List<String> all = new ArrayList<>(log);
            return all.subList(Math.max(0, all.size() - n), all.size());
        }

        /** JSON shape for the API: like a history row ({@code RunViews.summary}) plus elapsed time and live statistics. */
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

    /** Target profiles: the {@code *.properties} files in the config folder with safe names, sorted. */
    public List<String> profiles() throws IOException {
        try (Stream<Path> files = Files.list(config.configPath())) {
            return files.map(p -> p.getFileName().toString())
                    .filter(n -> RunRequest.PROFILE_NAME.matcher(n).matches())
                    .sorted()
                    .toList();
        }
    }

    /** The profile for a run that names none: {@code lab.properties} if present, otherwise the first one. */
    public String defaultProfile() throws IOException {
        List<String> all = profiles();
        return all.contains("lab.properties") || all.isEmpty() ? "lab.properties" : all.get(0);
    }

    /**
     * Starts a run and returns at once; JMeter runs in the background.
     *
     * <p>The command line is {@code jmeter -n -t <plan> -q <profile>} followed by one {@code -J} property
     * per run setting (so the run's settings override the profile's), {@code -l results.jtl},
     * {@code -j jmeter.log} and {@code -e -o report} to generate the HTML report when the run ends.
     *
     * @throws IllegalStateException if a run is still in progress (the API returns 409)
     * @throws IllegalArgumentException if the profile isn't in the config folder (the API returns 400)
     */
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
        // run.id and run.label tag the live Prometheus metrics (the dashboard's run annotations).
        Map<String, String> props = new LinkedHashMap<>(request.jmeterProperties());
        props.put("run.id", id);
        props.put("run.label", request.label());
        props.put("run.title", request.label().isEmpty() ? "Run " + id : "Run " + id + " " + request.label());
        props.forEach((k, v) -> cmd.add("-J" + k + "=" + v));
        if (request.generators() > 0) {
            // Servers only get what is sent with -G: the profile file, then this run's overrides.
            // -R lists the first N servers; each runs the whole plan with its share of the load (the
            // samplers divide rates and attempts by generator.count, threads were divided by RunRequest).
            cmd.add("-R" + String.join(",", remoteHosts().subList(0, request.generators())));
            cmd.add("-G" + profile);
            props.forEach((k, v) -> cmd.add("-G" + k + "=" + v));
            cmd.add("-Jserver.rmi.ssl.disable=true");
            // The servers stream their samples back to this client over RMI on fixed ports.
            cmd.add("-Jclient.rmi.localport=" + CLIENT_RMI_PORT);
        }
        // Console summaries every 5 s drive the live tiles in the UI.
        cmd.add("-Jsummariser.interval=5");
        cmd.addAll(List.of(
                "-l", run.dir.resolve("results.jtl").toString(),
                "-j", run.dir.resolve("jmeter.log").toString(),
                "-e", "-o", run.dir.resolve("report").toString()));

        // stderr is merged into stdout so the one pump thread sees everything; JMeter runs in the run folder.
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true).directory(run.dir.toFile());
        pb.environment().put("JVM_ARGS", jvmArgs);
        // Recorded before JMeter starts, so the run shows in the history while it is going.
        store.started(id, request, run.started);
        run.addLog("$ " + String.join(" ", cmd));
        run.process = pb.start();
        current = run;
        Thread.ofVirtual().name("jmeter-" + id).start(() -> pump(run));
        return run;
    }

    /**
     * Follows JMeter's console until it exits, on a virtual thread per run. Each line goes to the console
     * tail; summariser lines also update the live totals. When JMeter exits (or its output is lost) the
     * results are recorded, and only then is the run marked as ended.
     */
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
            // End of output means JMeter has closed stdout, normally because it is exiting.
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

    /**
     * Asks JMeter to finish gracefully; kills it if it hasn't exited within a minute.
     *
     * <p>JMeter's {@code shutdown.sh} sends a message to the UDP shutdown port of the JMeter process on
     * this host (which is why only one run can be active): threads finish their current sample, then the
     * results file and HTML report are written as for a normal end. In distributed mode the client passes
     * the shutdown on to the servers.
     *
     * @return false if no run is in progress (the API returns 409)
     */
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

    /** The current run, or the last one; null if there has been none since start-up. */
    public Run current() {
        return current;
    }
}
