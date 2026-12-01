CONFIDENTIALITY: PUBLIC
STATUS: DRAFT - UNREVIEWED

# Scripts

## `gen_dashboard.py`

This script generates the Grafana dashboard **AD authentication load test** (uid `ad-loadtest`) as `charts/ad-loadtest/dashboards/ad-loadtest.json`. Both deployments use that one file:

- The Helm chart puts it in the `<release>-dashboards` ConfigMap.
- Docker Compose mounts the directory into Grafana.

```bash
python3 scripts/gen_dashboard.py charts/ad-loadtest/dashboards/ad-loadtest.json
```

It needs only Python 3's standard library. It prints the number of panels it wrote.

### What it builds

The dashboard has a `transaction` variable (multi-select, from `adlt_samples_total`) that filters every results panel. It also has a **Test runs** annotation, from `adlt_run_info`, marking each run's start and end with its id and label. The panels are in these rows:

| Row | Source |
|---|---|
| Overview: requests, throughput, mean and p95 response, errors, active threads | `adlt_*` from the JMeter PrometheusListener |
| Per transaction: throughput, p95, mean, errors, summary table, errors by response code | `adlt_*` |
| Load generators (workers): JVM CPU and heap | job `workers` |
| Domain controller (Samba container): CPU and memory | Telegraf Docker metrics (Compose) or cAdvisor (Kubernetes) |
| Domain controllers (Windows performance counters): CPU, LSASS CPU and working set, Kerberos and NTLM authentications, LDAP binds and searches, ATQ latency, Netlogon semaphore waiters | Telegraf on each DC, job `dc` |

Each transaction has a fixed colour (the `SERIES` map). Its profile variants, such as `LDAP bind [heavy]`, keep that colour with a dashed or dotted line (`PROFILE_DASH`).

### When to re-run it

Edit the script and re-run it instead of editing the JSON. Commit both files. You need to re-run it after any of these changes:

- you add, remove or change a panel, query, colour or layout
- you rename or add a sampler in `jmeter/ad-auth.jmx`, so the transaction colours still match (add it to `SERIES`)
- you add or rename a labelled user profile (`PROFILE_DASH`)
- you change the metric names in the samplers' PrometheusListener, or the Telegraf measurement names in `infra/aws/ad/telegraf.ps1.tftpl`

After the change is deployed, the chart's Grafana pod restarts because of a checksum annotation on the dashboards. Compose's Grafana picks up the changed file from its mount.

## `render-diagrams.sh`

Renders the Mermaid diagrams in `docs/diagrams/*.mmd` to PNGs in `docs/images`, using the `minlag/mermaid-cli` image in Docker. Run it with `make diagrams` after editing a diagram. It renders each one as SVG first to read its natural size, then as a PNG at twice that size, so text stays the same size relative to the diagram. See [docs/README.md](../docs/README.md).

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
| IDR-001 | scripts/gen_dashboard.py | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | What the script generates and how |
| IDR-002 | charts/ad-loadtest/templates/grafana.yaml | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | How the chart loads the dashboard |
| IDR-003 | docker-compose.yml | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | How Compose loads the dashboard |
| IDR-004 | Conversation with Paul Carlton | Conversation | Paul Carlton, Claude | 01 December 2026 | Internal | Request for documentation and comments |
