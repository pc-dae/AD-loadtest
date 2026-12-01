CONFIDENTIALITY: PUBLIC
STATUS: DRAFT - UNREVIEWED

# AD-loadtest controller

The controller is the Java backend of AD-loadtest. It is a Micronaut 4 application on Java 21 that:

- serves the React UI and a JSON API on port 8080
- validates run requests and turns them into JMeter properties
- runs JMeter as a child process, either generating the load itself or driving remote JMeter servers as load generators
- follows JMeter's console to report live progress
- when a run ends, stores its settings, outcome, per-transaction results and the domain controllers' (DCs') and load generators' resource use in PostgreSQL
- serves run history, run detail and side-by-side comparisons from the database
- serves each run's JMeter HTML report and raw results under `/results/`

It has no authentication. Compose publishes it on loopback only; anywhere else, put it behind an authenticating proxy.

![Local architecture](../docs/images/architecture-local.png)

## Package layout

All classes are under `src/main/java/io/github/pcdae/adloadtest/controller/`.

| Class | Package | Role |
|---|---|---|
| `Application` | (root) | Entry point; starts Micronaut (HTTP server, connection pool, Flyway migrations) |
| `ControllerConfig` | (root) | The `adloadtest.*` settings: folders, JMeter location, remote generators, Grafana and Prometheus URLs |
| `ApiController` | `api` | REST endpoints under `/api`, and the mapping of errors to 400 and 409 responses |
| `RunViews` | `api` | Builds the JSON for history, run detail and comparisons from database rows |
| `RunRequest` | `runs` | A validated run request; parses and checks the form, and produces the JMeter properties |
| `RunManager` | `runs` | The test orchestrator: builds the JMeter command line, starts and stops JMeter, keeps the live state of the current run |
| `RunResults` | `runs` | Reads a results folder: `report/statistics.json` and `results.jtl` |
| `RunStore` | `runs` | Writes runs to PostgreSQL when they start, stop and end; imports result folders from command-line runs |
| `ResourceMetrics` | `metrics` | Queries Prometheus for DC and load-generator resource use over a run's steady state |
| `TestRun`, `TestRunRepository` | `store` | Entity and repository for the `test_run` table |
| `RunTransaction`, `RunTransactionRepository` | `store` | Entity and repository for the `run_transaction` table |
| `RunResourceMetric`, `RunResourceMetricRepository` | `store` | Entity and repository for the `run_resource_metric` table |

The repositories are Micronaut Data JDBC interfaces. Micronaut Data generates their SQL at compile time from the method names, for example `findAllOrderByStartedAtDesc` and `updateOutcome`.

Other files:

| Path | Purpose |
|---|---|
| `src/main/resources/application.yml` | Configuration; see [Configuration](#configuration) |
| `src/main/resources/db/migration/V1__runs.sql` | Flyway migration that creates the schema |
| `src/main/resources/logback.xml` | Logs to the console at `info` |
| `src/test/java/.../runs/RunRequestTest.java` | Form validation, defaults and thread splitting |
| `src/test/java/.../runs/RunResultsTest.java` | Parsing of `statistics.json` and `results.jtl`, steady-state calculation |
| `src/test/resources/runs/sample/` | A minimal results folder for `RunResultsTest` |
| `frontend/` | The React UI; see [frontend/README.md](frontend/README.md) |

## REST API

All endpoints return JSON. Errors have the form `{"error": "message"}`.

| Method and path | Parameters | Success response | Errors |
|---|---|---|---|
| `GET /api/config` | none | `{grafanaUrl, dashboardUid, generators}`. `dashboardUid` is always `ad-loadtest`. `generators` lists the remote JMeter servers (`REMOTE_HOSTS`) and is empty when JMeter runs in the controller | |
| `GET /api/profiles` | none | Sorted list of the `*.properties` files in the config folder, for example `["lab.properties"]` | |
| `GET /api/status` | none | `{state}` when no run has happened since start-up. Otherwise `{state, run, log}`: `state` is `idle`, `running` or `stopping`; `run` is the live run (see below); `log` is the last 40 console lines | |
| `GET /api/runs` | none | Run history, newest first: one summary per run (see below). It first imports any new result folders, and replaces the stored row of the run in progress with its live state | |
| `GET /api/runs/{id}` | `id`: run id | The run summary plus `transactions` (one row per transaction, ordered by name) and `resources` (`{scope, host, metric, unit, value}` per row) | 400 for an unknown id |
| `POST /api/runs` | Form-encoded or JSON body; see [Run fields](#run-fields) | 201 with the new run, in the live-run shape | 400 for invalid fields or an unknown profile; 409 if a run is in progress |
| `POST /api/runs/stop` | none | 202 with `{"stopping": true}` | 409 if no run is in progress |
| `GET /api/compare` | Query `a` and `b`: run ids | `{a, b, transactions, resources}`; see [Comparisons](#comparisons) | 400 if either run is unknown |
| `GET /health` | none | Micronaut's health endpoint, used by the Helm chart's probes | |

Static content is served by Micronaut's static-resource router rather than by the API:

| Path | Content |
|---|---|
| `/**` | The React UI, from `public/` in the jar |
| `/results/**` | The results folder: `/results/<id>/report/index.html` is a run's HTML report, `/results/<id>/results.jtl` its raw samples |

### Run summary

A run summary (from `GET /api/runs`, `GET /api/runs/{id}` and each side of a comparison) is built by `RunViews.summary`. The run's stored settings are copied to the top level first, then these fields are added (so they win over a setting of the same name):

| Field | Meaning |
|---|---|
| `id`, `label`, `profile` | Run id, label and target profile |
| `source` | `web` (started by the controller) or `cli` (imported from a command-line results folder) |
| `status` | `running`, `completed`, `stopped` or `failed` |
| `startedAt`, `endedAt` | ISO-8601 instants |
| `exitCode` | JMeter's exit code; null for imported runs |
| `stopRequested`, `hasReport` | Whether a stop was requested; whether the HTML report exists |
| `total` | `{samples, errors, errorPct, throughput, avgMs}` from the report's "Total" row, or null |
| `firstSampleMs`, `lastSampleMs`, `windowStartMs` | Sample window and steady-state start, in ms since the epoch |

The live run (from `GET /api/status`, `POST /api/runs`, and in place of the history row while a run is going) is built by `RunManager.Run.toMap`. It has `id`, `source` (`web`), every run field, `startedAt`, `endedAt`, `elapsedSec`, `exitCode`, `stopRequested`, `hasReport`, and two maps parsed from JMeter's summariser: `total` (the run so far) and `interval` (the last 5 seconds). Each map holds `samples`, `window`, `throughput`, `avgMs`, `minMs`, `maxMs`, `errors`, `errorPct` and, when JMeter prints it, `active` (active threads).

### Run fields

`POST /api/runs` accepts form fields or a JSON object. JSON values may be numbers or strings: the controller turns every value into a string and validates it in `RunRequest.fromForm`. Missing or blank fields take the default.

| Field | Default | Allowed | JMeter property |
|---|---|---|---|
| `profile` | `lab.properties` if it exists, otherwise the first profile (the chart names its profile `<release>.properties`) | A file name matching `[A-Za-z0-9._-]+\.properties` that exists in the config folder | Passed with `-q` |
| `label` | empty | Up to 60 letters, digits, spaces and `. _ : + ( ) / -` | `run.label` |
| `duration` | 120 | 1 to 86,400 seconds | `duration` |
| `rampup` | 10 | 0 to 3,600 seconds | `rampup` |
| `thinkMs` | 0 | 0 to 60,000 ms | `think.ms` |
| `authzBindAs` | `user` | `user` or `service` | `authz.bindAs` |
| `<p>Threads` | 5 | 0 to 5,000, whole number; a multiple of the number of generators | `<p>.threads` (divided by the number of generators) |
| `<p>Rate` | 0 (no limit) | 0 to 100,000 attempts per second for the whole run | `<p>.rate` |
| `<p>Attempts` | 0 (no limit) | 0 to 100,000,000 for the whole run | `<p>.iterations` |
| `badPasswordPct` | 0 | 0 to 100 | `badPassword.percent` |
| `badPasswordMaxPerUser` | 0 | 0 to 1,000 | `badPassword.maxPerUser` |
| `targetHosts` | empty (use the profile's DCs) | Host names or IP addresses, comma separated; spaces are removed | `ad.host` (only when set) |
| `generators` | all available | 1 to the number of remote generators; ignored when there are none | `generator.count` |

`<p>` is one of the protocol prefixes `ldap`, `kerberos`, `ntlm` and `computer`. At least one protocol must have threads. The total of threads, rates and attempts is for the whole run, across all generators.

The validation patterns are a security boundary as well as a convenience: the profile name becomes a file path, and every value becomes a JMeter command-line argument. The tests check that `../etc/passwd`, `<script>` and `dc1;rm -rf` are rejected.

## The life of a run

![Run sequence](../docs/images/run-sequence.png)

1. **Form.** The UI (or a script) posts the run fields to `POST /api/runs`. `ApiController.start` flattens the body to strings.
2. **Validation.** `RunRequest.fromForm` applies the defaults, checks every field and throws `IllegalArgumentException` for the first problem. The API returns it as a 400 with the message, which the UI shows.
3. **Start checks.** `RunManager.start` is `synchronized`. It refuses with `IllegalStateException` (409) if the current run hasn't ended, and with `IllegalArgumentException` (400) if the profile isn't in the config folder.
4. **Run id and folder.** The id is the UTC start time, `yyyyMMdd-HHmmss`. The controller creates `<results-dir>/<id>/`.
5. **Command line.** The controller runs:

   ```
   <jmeter-home>/bin/jmeter -n -t <config-dir>/<plan> -q <config-dir>/<profile>
       -J<property>=<value> ...                 one per run setting, plus run.id, run.label, run.title
       [-R<gen1>,<gen2> -G<profile> -G<property>=<value> ...
        -Jserver.rmi.ssl.disable=true -Jclient.rmi.localport=60000]     only with remote generators
       -Jsummariser.interval=5
       -l <run>/results.jtl -j <run>/jmeter.log -e -o <run>/report
   ```

   `-q` loads the target profile, and the `-J` properties override it, so a run's settings win over the profile's. `-e -o` makes JMeter generate the HTML report when the run ends. The environment variable `JVM_ARGS` gives JMeter's JVM the Kerberos configuration (`-Djava.security.krb5.conf`), `-Djavax.security.auth.useSubjectCredsOnly=true` and, when `RMI_HOSTNAME` is set, `-Djava.rmi.server.hostname`.
6. **Record.** `RunStore.started` inserts the `test_run` row with status `running` and the request as its settings. JMeter is then started in the run folder, with stderr merged into stdout.
7. **Live progress.** A virtual thread (`RunManager.pump`) reads JMeter's console line by line. It keeps the last 200 lines in memory and parses each summariser line (every 5 seconds) with a regular expression: `summary +` lines give the last interval and `summary =` lines the run so far. `GET /api/status` returns these, and the UI polls it every 2 seconds. JMeter's Prometheus listener feeds Grafana at the same time, tagged with `run.id` and `run.label`.
8. **Stop (optional).** `POST /api/runs/stop` flags the run, sets `stop_requested` in the database and runs JMeter's `bin/shutdown.sh`. That asks JMeter, through its shutdown port, to let threads finish their current sample and end normally, so the results file and report are still written. If JMeter hasn't exited after 60 seconds, the controller kills it. If `shutdown.sh` can't be started, the controller terminates JMeter straight away.
9. **Results.** When JMeter's output ends, the pump thread waits for the exit code and calls `RunStore.finished`. The status is `stopped` if a stop was requested, `completed` for exit code 0, and `failed` otherwise. `RunStore` then:
   - reads `report/statistics.json` and replaces the run's `run_transaction` rows (one per transaction, plus "Total")
   - scans `results.jtl` for the sample window: the earliest sample start and the latest sample end
   - works out the steady-state start: first sample plus ramp-up, or the first sample if ramp-up is as long as the run
   - updates `test_run` with the status, exit code, totals from the "Total" row, sample window and whether the report exists
   - if `PROMETHEUS_URL` is set and there were samples, queries Prometheus for resource use over the steady state and replaces the run's `run_resource_metric` rows
10. **End.** Only after recording does the run count as ended, so a new run can't start while the last one is still being stored. If recording fails, the status is still written without the totals; a Prometheus failure only loses the resource figures.

### Parsing the results

| File | What is read | How |
|---|---|---|
| `report/statistics.json` | Per-transaction statistics | A JSON object keyed by transaction name (the sampler label, for example `LDAP bind [heavy]`). From each entry: `sampleCount`, `errorCount`, `errorPct`, `throughput`, `meanResTime`, `medianResTime`, `pct1ResTime`, `pct2ResTime`, `pct3ResTime` and `maxResTime`. With JMeter's default report settings, `pct1`, `pct2` and `pct3` are the 90th, 95th and 99th percentiles |
| `results.jtl` | Sample window | JMeter's CSV format; the header must start `timeStamp,elapsed,`. Only the first two columns of each line are read, as a stream. Lines that don't parse (continuations of multi-line messages) are skipped. Lines aren't in start-time order, so the window is the minimum `timeStamp` and the maximum `timeStamp + elapsed` |
| `report/index.html` | Report present | Existence only |

Statistics come from JMeter's report rather than being recomputed, so the stored figures, including the exact percentiles, match the HTML report.

### Command-line runs

`make test` runs JMeter without the controller and writes to the same results folder. `RunStore.importResultFolders` adds any folder that has a `results.jtl`, a name matching `[A-Za-z0-9._-]+`, and no row in the database. It runs at start-up and on every `GET /api/runs`. Imported runs get `source` `cli` (or `web` if the folder has a `run.properties` file from an earlier controller version, whose settings are then imported), status `completed`, and start and end times from the sample window. They are then recorded exactly like a web run, including resource use if Prometheus still holds data for that window.

## Distributed load generators

With `REMOTE_HOSTS` set (for example `gen1,gen2` from `make up-distributed`, or the chart's StatefulSet of JMeter servers), the controller's JMeter process becomes a JMeter client:

- `-R` lists the first `generators` servers from `REMOTE_HOSTS`.
- Each server only receives what is sent with `-G`: the profile file, then each run property. The `-J` properties stay on the client.
- The servers run the whole plan each and stream their samples back over RMI. The client listens on port 60000 (`client.rmi.localport`) and the following few ports, fixed so that they can be allowed through. RMI over SSL is disabled.
- `RMI_HOSTNAME` sets the name the servers use to call the client back (`controller` in Compose).
- All samples land in one `results.jtl`, one report and one console summary, so the rest of the run's life is the same as a local run.

The load is split like this:

| Setting | Split by | Where |
|---|---|---|
| Threads per protocol | Divided by the number of generators; must divide exactly | `RunRequest.jmeterProperties` (the controller) |
| Rates and attempts | Sent run-wide with `generator.count`; each generator takes its share using its `generator.index` (set when the server starts), so the shares add up exactly | `Generators.share` in the samplers |
| Target DCs | Each thread sticks to one DC; each generator starts the list at a different DC | `Generators` in the samplers |

Without remote generators, the controller's own JMeter is generator 0 of 1 and any `generators` field is ignored.

## Database schema

Flyway applies `src/main/resources/db/migration/V1__runs.sql` at start-up. Don't edit an applied migration: Flyway checksums each file, including its comments, and refuses to start against a database migrated from a different version. Add a `V2__...sql` file instead.

### `test_run`

One row per run.

| Column | Type | Meaning |
|---|---|---|
| `id` | `VARCHAR(64)` PK | Run id and results folder name |
| `label` | `VARCHAR(60)` | Free-text label, for example `baseline` |
| `profile` | `VARCHAR(255)` | Target profile |
| `source` | `VARCHAR(8)` | `web` or `cli` |
| `settings` | `JSONB` | The validated request (`RunRequest.toMap`), with run-wide thread counts |
| `status` | `VARCHAR(16)` | `running`, `completed`, `stopped` or `failed` |
| `started_at`, `ended_at` | `TIMESTAMPTZ` | Start and end |
| `exit_code` | `INTEGER` | JMeter's exit code |
| `stop_requested` | `BOOLEAN` | A stop was requested |
| `samples`, `errors`, `error_pct`, `throughput`, `avg_ms` | numeric | Totals from the report's "Total" row |
| `first_sample_ms`, `last_sample_ms` | `BIGINT` | Sample window, ms since the epoch |
| `window_start_ms` | `BIGINT` | Steady-state start, the beginning of the window used for resource metrics |
| `has_report` | `BOOLEAN` | `report/index.html` exists |

Indexed on `started_at DESC` for the history list.

### `run_transaction`

One row per transaction per run, plus a "Total" row. Unique on `(run_id, name)`; deleted with the run.

| Column | Meaning |
|---|---|
| `run_id` | The run |
| `name` | Transaction (sampler label) |
| `samples`, `errors`, `error_pct`, `throughput` | Counts, error percentage and samples per second |
| `mean_ms`, `median_ms`, `p90_ms`, `p95_ms`, `p99_ms`, `max_ms` | Response times in ms |

### `run_resource_metric`

One row per measurement per host per run, captured from Prometheus when the run ends. Indexed on `run_id`; deleted with the run.

| Column | Meaning |
|---|---|
| `run_id` | The run |
| `scope` | `dc` or `worker` (load generator) |
| `host` | DC host name, Samba container or pod name, or the worker's Prometheus instance |
| `metric` | Measurement name, for example `CPU` or `LSASS working set` |
| `unit` | `percent`, `bytes`, `MB`, `ms`, `/s`, `cores`, or empty for counts |
| `value` | Average, peak or minimum over the steady state, depending on the metric |

## Comparisons

`GET /api/compare?a=<id>&b=<id>` puts two runs side by side, typically a baseline and the same load with a security agent on the DCs. Because everything comes from the database, any two stored runs can be compared, however long ago they ran.

- **Transactions** are matched by name. "Total" comes first, then run A's transactions alphabetically, then any only run B has. Each row is `{transaction, a, b}`, where `a` and `b` hold `samples, errors, errorPct, throughput, mean, median, p90, p95, p99, max`, or null if that run has no such transaction.
- **Resources** are matched on scope, host and metric, and sorted by them. Each row is `{scope, host, metric, unit, a, b}`.
- The response also holds both run summaries as `a` and `b`, including their sample windows, which the UI uses to link to each run's time range in Grafana.

The controller returns raw figures. The UI works out the change from A to B and highlights it.

### Resource metrics

`ResourceMetrics` runs one Prometheus instant query per metric, evaluated at the end of the steady state, with a range selector as long as the steady state. Every metric is queried in every environment; those with no data are left out, so the same list works in Compose, kind and AWS.

| Scope | Source (Prometheus job) | Metrics |
|---|---|---|
| `dc` | Windows DCs: Telegraf performance counters (`dc`), per `host` | CPU (avg), LSASS CPU (avg), LSASS working set (max), available memory (min), LDAP binds/s, searches/s and bind time (avg), Kerberos and NTLM authentications (avg), ATQ request latency (avg), ATQ queued requests (max), Netlogon semaphore waiters (max), Netlogon semaphore timeouts (increase over the window) |
| `dc` | Samba DC in Compose: Telegraf's Docker input (`docker`), per `container_name` | CPU percent (avg), memory (max) |
| `dc` | Samba DC in Kubernetes: cAdvisor (`cadvisor`, container `samba`), per `pod` | CPU percent (rate), working set (max) |
| `worker` | Load generators' JVM (`workers`), per `instance` | CPU in cores (CPU seconds over the window divided by its length), heap used (max) |

Any non-200 response from Prometheus aborts the whole capture, and the run is stored without resource figures.

## Configuration

`application.yml` reads environment variables with defaults. The `adloadtest.*` keys are bound to `ControllerConfig`.

| Key | Environment variable | Default | Purpose |
|---|---|---|---|
| `micronaut.server.port` | `PORT` | `8080` | HTTP port |
| `adloadtest.config-dir` | `CONFIG_DIR` | `/config` | Test plan, target profiles and `krb5.conf` (the repository's `jmeter/` folder) |
| `adloadtest.results-dir` | `RESULTS_DIR` | `/results` | Run folders; also served at `/results/` |
| `adloadtest.jmeter-home` | `JMETER_HOME` | `/opt/apache-jmeter` | JMeter installation |
| `adloadtest.plan` | `PLAN` | `ad-auth.jmx` | Test plan, relative to the config folder |
| `adloadtest.krb5-conf` | `KRB5_CONF` | `<config-dir>/krb5.conf` | Kerberos configuration for JMeter's JVM |
| `adloadtest.remote-hosts` | `REMOTE_HOSTS` | empty | JMeter servers to use as load generators, comma separated |
| `adloadtest.rmi-hostname` | `RMI_HOSTNAME` | empty | Host name the JMeter servers call back to |
| `adloadtest.grafana-url` | `GRAFANA_URL` | `http://localhost:3000` | Browser-facing Grafana URL for the embedded dashboard |
| `adloadtest.prometheus-url` | `PROMETHEUS_URL` | empty (disabled) | Prometheus for resource capture |
| `datasources.default.url` | `DATABASE_URL` | `jdbc:postgresql://localhost:5432/adloadtest` | PostgreSQL JDBC URL |
| `datasources.default.username` | `DATABASE_USER` | `adloadtest` | Database user |
| `datasources.default.password` | `DATABASE_PASSWORD` | `adloadtest` | Database password |

Flyway is enabled for the default data source and the health endpoint is open. Compose (`docker-compose.yml`) and the chart (`charts/ad-loadtest/templates/controller.yaml`) set these variables for their environments.

## How the UI is built into the jar

`pom.xml` uses `frontend-maven-plugin` on `frontend/`:

1. `install-node-and-npm` installs Node (`node.version`, currently v26.13.1) into `target/`.
2. `npm ci --no-audit --no-fund` installs the UI's dependencies.
3. `npm run build`, in the `generate-resources` phase, type-checks the UI and runs Vite, which writes to `target/classes/public`.

The jar therefore contains the UI under `public/`, and Micronaut serves it from the classpath at `/`. Pass `-Dfrontend.skip=true` to skip all three steps, for example when only the Java code has changed (the jar then has no UI unless `target/classes/public` is already there). See [frontend/README.md](frontend/README.md) for the UI itself and for working on it with hot reload.

The POM inherits from `micronaut-parent` 4.10.25 for dependency management and packaging, and is built as a module of the repository's root `pom.xml` together with the samplers. The annotation processors (Micronaut inject, Data, HTTP validation, Serde and validation) generate the bean definitions, repository queries and JSON serialisers at compile time.

## Build, test and run

| Task | Command |
|---|---|
| Build everything (samplers, controller and UI) | `make build` (runs `mvn -B -q package` at the repository root) |
| Build only the controller | `mvn -pl controller package` from the repository root |
| Skip the UI build | add `-Dfrontend.skip=true` |
| Run the unit tests | `mvn -pl controller test` (the tests need no database or JMeter) |
| Build the image (JMeter, samplers and controller) | `make images` |
| Run with the lab | `make up`, then `make ui` to open http://localhost:8080 |
| Run with two load generators | `make up-distributed` |

The Docker image (`docker/jmeter/Dockerfile`) builds the controller with Maven and runs it as `java -jar /opt/ad-loadtest/controller.jar`, with JMeter installed at `/opt/apache-jmeter`.

To run the jar outside Docker, provide PostgreSQL and JMeter and point the controller at them, for example:

```bash
CONFIG_DIR=$PWD/jmeter RESULTS_DIR=$PWD/results JMETER_HOME=/path/to/apache-jmeter \
DATABASE_URL=jdbc:postgresql://localhost:5432/adloadtest \
java -jar controller/target/ad-loadtest-controller.jar
```

JMeter's `lib/ext` must contain the samplers jar (`samplers/target/ad-loadtest.jar`), and the DC named in the profile must be reachable. The Compose PostgreSQL isn't published to the host, so use your own database for this.

---

## Document Provenance

### AI Generation Disclosure

| Field | Value |
|---|---|
| AI Involvement | Drafted |
| AI Model | Claude Opus 5.5 (claude-opus-5-5) |
| AI Platform | Claude Code (Anthropic) |
| Human Accountable | Paul Carlton, Daemon Solutions |
| Date of Generation | 01 December 2026 |
| Document Status | DRAFT - UNREVIEWED |
| Human Oversight Record | Unreviewed |
| Personal Data Flag | No personal data. Test accounts are synthetic. |
| Intended Audience | Engineers and stakeholders working on AD-loadtest; public repository |
| Known Limitations | Describes AD-loadtest 0.5.0; generated from the source code and may lag later changes. |
| Confidentiality Classification | PUBLIC |
| Version | v0.1 |

### Input Document Register

| Ref | Document Title | Document Type | Author / Source | Date | Classification | How Used |
|---|---|---|---|---|---|---|
| IDR-001 | `controller/src/main/java/.../runs/` (`RunManager`, `RunRequest`, `RunStore`, `RunResults`) | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Run lifecycle, validation, JMeter command line, results parsing and storage |
| IDR-002 | `controller/src/main/java/.../api/` (`ApiController`, `RunViews`) | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | REST API, response shapes and comparisons |
| IDR-003 | `controller/src/main/java/.../metrics/ResourceMetrics.java` | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Prometheus queries for resource metrics |
| IDR-004 | `controller/src/main/java/.../store/` (entities and repositories), `controller/src/main/resources/db/migration/V1__runs.sql` | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Database schema |
| IDR-005 | `controller/src/main/java/.../Application.java`, `ControllerConfig.java`, `controller/src/main/resources/application.yml`, `logback.xml` | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Configuration and environment variables |
| IDR-006 | `controller/pom.xml`, `controller/frontend/vite.config.ts`, `controller/frontend/package.json` | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Build and UI packaging |
| IDR-007 | `controller/src/test/` (`RunRequestTest`, `RunResultsTest`, sample results folder) | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Tested behaviour and examples |
| IDR-008 | `samplers/src/main/java/.../common/Generators.java` | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | How generators share rates, attempts and DCs |
| IDR-009 | `docker-compose.yml`, `Makefile`, `docker/jmeter/Dockerfile`, `charts/ad-loadtest/templates/controller.yaml` | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Deployment settings, build and run commands |
| IDR-010 | `README.md` (repository root), `controller/frontend/README.md`, `controller/frontend/src/App.tsx` | Documentation | pc-dae/AD-loadtest | 01 December 2026 | Public | Context, UI polling behaviour and cross-references |
| IDR-011 | Conversation with Paul Carlton | Conversation | Paul Carlton, Claude | 01 December 2026 | Internal | Request for documentation and comments |
