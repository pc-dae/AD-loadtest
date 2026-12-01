CONFIDENTIALITY: PUBLIC
STATUS: DRAFT - UNREVIEWED

# AD-loadtest web UI

The single-page React 19 + TypeScript dashboard for the AD-loadtest controller. It lets you configure, start and stop JMeter runs, watch the live run, see the Grafana dashboard, browse run history and compare two runs. It talks only to the controller's JSON API (`/api/*`) and links to the JMeter HTML reports the controller serves under `/results/`.

The UI has no routing, no state library and no authentication. The controller itself has no authentication either, so keep it on loopback or behind an authenticating proxy.

## Layout

| File | What it does |
|---|---|
| `index.html` | Page shell with the `#root` element; loads `src/main.tsx` |
| `src/main.tsx` | Mounts `App` in React `StrictMode` and imports the stylesheet |
| `src/App.tsx` | Page layout, shared state and all polling: config, profiles, status, run history |
| `src/api.ts` | `api()` and `postJson()`: `fetch` wrappers that parse JSON and turn `{ "error": … }` responses into exceptions |
| `src/types.ts` | Types for the API responses (`Config`, `Run`, `Status`, `TxStats`, `Comparison`) and the `PROTOCOLS` list |
| `src/format.ts` | Number, duration, metric and percentage-change formatting (en-GB); missing values show as `–` |
| `src/components/RunForm.tsx` | New-run form, Start and Stop |
| `src/components/LivePanel.tsx` | Progress, headline figures and JMeter console for the current or last run |
| `src/components/RunHistory.tsx` | Table of all runs with links to their HTML reports |
| `src/components/CompareRuns.tsx` | Side-by-side comparison of two finished runs |
| `src/styles.css` | All styling |
| `vite.config.ts` | Build output directory and dev-server proxy |
| `package.json` | Package `ad-loadtest-ui`; scripts `dev` (`vite`), `typecheck` (`tsc --noEmit`) and `build` (`tsc --noEmit && vite build`); dependencies React 19, with Vite 8, `@vitejs/plugin-react` and TypeScript as dev dependencies. Its `version` field still reads `0.4.0`. |

## API calls

| Method and path | Called from | When |
|---|---|---|
| `GET /api/config` | `App` | Once on load: Grafana URL, dashboard UID (`ad-loadtest`) and the remote load-generator hosts |
| `GET /api/profiles` | `App` | Once on load: the `*.properties` target profiles |
| `GET /api/status` | `App` | Every 2 seconds: state (`idle`, `running`, `stopping`), the current or last run, and the last 40 console lines |
| `GET /api/runs` | `App` | When the polled state changes, every 10 seconds while a run is active, after Start, and on Refresh |
| `POST /api/runs` | `RunForm` | Start run, with a JSON `RunRequest` body |
| `POST /api/runs/stop` | `RunForm` | Stop (graceful) |
| `GET /api/compare?a=<id>&b=<id>` | `CompareRuns` | Compare button |

`GET /api/runs/{id}` exists in the API but the UI does not use it.

Errors from the API arrive as `{ "error": "message" }` with status 400 (validation) or 409 (a run is already active, or there is none to stop). `api()` throws that message and the form or comparison card shows it.

## Screens and panels

The page is one screen, top to bottom.

### Header

Shows the state from `/api/status` as a pill (`Idle`, `Running`, `Stopping`, or `Controller unreachable` when a status poll fails) and an **Open Grafana** link to the dashboard over the last 15 minutes.

### New run (`RunForm`)

Every input is inside one fieldset that is disabled while a run is active. Start is disabled while a run is active or a start request is in flight. Stop is enabled only in the `running` state. After a successful start, `App` reloads the run history on the next poll.

The default profile is `lab.properties` when it exists, otherwise the first profile. The input `min`/`max` limits match the backend's limits, so the browser catches most mistakes; the controller (`RunRequest.fromForm`) does the authoritative validation and its error message appears under the form.

### Live (`LivePanel`)

Renders the polled `/api/status` response; it makes no calls of its own.

| Element | Source |
|---|---|
| Progress bar and text | `elapsedSec` against `duration` while running ("of up to", because attempt totals can end a run early); afterwards the outcome: completed, stopped early or failed with the exit code |
| Throughput, Avg response | Latest 5-second JMeter summary (`interval`) while running; whole-run `total` afterwards |
| Errors, Samples | Whole-run `total` |
| Active threads | `interval.active` |
| JMeter console | Last 40 lines; auto-scrolls only while you are within 80 px of the bottom, so you can scroll up to read |

### Dashboard

An `<iframe>` of the Grafana dashboard `<grafanaUrl>/d/<dashboardUid>` in kiosk mode, last 15 minutes, refreshing every 5 seconds, in the light or dark theme to match the browser. It needs Grafana's anonymous access and `allow_embedding`, which the Docker Compose file and the Helm chart both turn on.

### Run history (`RunHistory`)

All runs from `/api/runs`, newest first, web and command-line. Columns: id, label, source, profile, threads per protocol (LDAP / Kerberos / NTLM / computers), duration, samples, requests per second, errors, outcome and a link to `/results/<id>/report/index.html` when the run has a report. Outcome is one of running, command line (a CLI run whose exit code was not recorded), stopped, completed or the failing exit code.

### Compare runs (`CompareRuns`)

Lists runs that have a report and are not running. Baseline (A) defaults to the second most recent and comparison (B) to the most recent; your own selection is kept. On **Compare** it calls `/api/compare` and shows:

- **Response times and errors** per transaction, with the `Total` row first: samples, requests per second, mean, p95 and p99 (ms) and error %. The mean and p95 deltas are coloured when they change by 5% or more (higher is worse).
- **Domain controllers and load generators**: steady-state resource metrics for A and B with an uncoloured delta. Bytes show in MB and percentages to one decimal place.
- Links to each run in Grafana, limited to its first and last sample times.

A delta shows `–` when either value is missing or the baseline is 0.

## Run form fields

The form posts JSON to `POST /api/runs`. The controller converts every value to a string and parses it with `RunRequest.fromForm`, so the same field names work as form-encoded data from `curl`.

| UI control | Field | Default | Range | Meaning |
|---|---|---|---|---|
| Target profile | `profile` | `lab.properties` or the first profile | a `*.properties` name | Target DCs, users and settings |
| Duration (s) | `duration` | 120 | 1–86,400 | Hard end of the run |
| Ramp-up (s) | `rampup` | 10 | 0–3,600 | Time to start all threads |
| Label | `label` | empty | up to 60 characters | Name for history and comparisons |
| *Protocol* Threads | `ldapThreads`, `kerberosThreads`, `ntlmThreads`, `computerThreads` | 5 each | 0–5,000 | 0 disables the protocol; at least one protocol needs threads |
| *Protocol* Rate /s | `<protocol>Rate` | 0 | 0–100,000, decimals allowed | Target attempts per second for the whole run; **0 means unpaced** |
| *Protocol* Attempts | `<protocol>Attempts` | 0 | 0–100,000,000 | Total attempts for the whole run; **0 means no count limit**, so the run ends on duration |
| Bad passwords (%) | `badPasswordPct` | 0 | 0–100 | Share of attempts sent with a wrong password |
| Max bad per user | `badPasswordMaxPerUser` | 0 | 0–1,000 | Cap per user to stay under the lockout threshold; 0 means no cap |
| Target DCs | `targetHosts` | empty | comma-separated host names or IPs | Replaces the profile's DCs when set |
| Load generators | `generators` | all available | 1 to the number available | Only sent, and only shown, when remote load generators exist |
| Think time (ms) | `thinkMs` | 0 | 0–60,000 | Pause between attempts |
| Authorisation lookup | `authzBindAs` | `user` | `user` or `service` | Whether the LDAP group check binds as each user or as the service account |

An attempt is one login: LDAP bind plus group check, Kerberos TGT plus service ticket, one NTLM session, or one computer-account Kerberos logon. The computer protocol defaults to 5 threads like the others since 0.5.0, so it runs unless you set it to 0.

With several load generators, the controller divides rates, attempts and threads between them, and rejects thread counts that are not a multiple of the generator count. The UI does not check this itself.

Under the load table, a live **plain-language check** (`loadSummary`) explains each protocol's settings before you start:

| Settings | Summary |
|---|---|
| Rate and attempts | Time the attempts need at that rate, with a warning if it is longer than the duration (the duration ends the run first) |
| Rate only | Attempts expected over the duration |
| Attempts only | Stops after that many attempts, as fast as the threads allow |
| Neither, or 0 threads | Not mentioned (unpaced until the duration ends, or disabled) |

## Build and packaging

Maven builds the UI as part of the controller module (`controller/pom.xml`, `frontend-maven-plugin` 2.0.2, working directory `frontend`):

| Execution | What it runs |
|---|---|
| `install-node` | Downloads Node (`node.version`, currently v26.13.1) and npm into `controller/target` |
| `npm-ci` | `npm ci --no-audit --no-fund` |
| `build-ui` (phase `generate-resources`) | `npm run build`: type-check, then `vite build` |

`vite build` writes to `../target/classes/public` (that is, `controller/target/classes/public`) and empties it first, so the files end up in the controller jar. Micronaut serves `classpath:public` at `/`, and the run results directory at `/results/**`. Set `-Dfrontend.skip=true` to skip the UI build, for example when only backend code has changed.

## Development

Run a controller on port 8080 (for example with `make up` from the repository root), then:

```bash
cd controller/frontend
npm install
npm run dev        # Vite dev server with hot reload
npm run typecheck  # tsc --noEmit
```

The dev server proxies `/api` and `/results` to `http://localhost:8080`, so API calls and report links work unchanged. Open the URL Vite prints (port 5173 by default). The API paths in the code are relative, which is why the same build works in the jar and under the proxy.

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
| IDR-001 | controller/frontend/src (App.tsx, components/*.tsx, api.ts, types.ts, format.ts, main.tsx) | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Screens, panels, polling and API calls |
| IDR-002 | controller/src/main/java/.../api/ApiController.java, RunViews.java | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Endpoints, response shapes and error codes |
| IDR-003 | controller/src/main/java/.../runs/RunRequest.java | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Run form field names, defaults and limits |
| IDR-004 | controller/frontend/vite.config.ts, package.json, tsconfig.json, index.html | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Build output, dev proxy and scripts |
| IDR-005 | controller/pom.xml, controller/src/main/resources/application.yml | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Maven UI build and static serving |
| IDR-006 | README.md, docker-compose.yml, charts/ad-loadtest/templates/grafana.yaml | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Context and Grafana embedding settings |
| IDR-007 | Conversation with Paul Carlton | Conversation | Paul Carlton, Claude | 01 December 2026 | Internal | Request for documentation and comments |
