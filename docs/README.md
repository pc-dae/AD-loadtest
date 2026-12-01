CONFIDENTIALITY: PUBLIC
STATUS: DRAFT - UNREVIEWED

# Diagrams

The PNG diagrams used by the READMEs are drawn in [Mermaid](https://mermaid.js.org/). Each source is in `diagrams/`, and its rendered PNG has the same name in `images/`.

| Diagram | Shows | Used in |
|---|---|---|
| [architecture-local](images/architecture-local.png) | The Docker Compose lab: controller, optional JMeter servers, Samba DC, PostgreSQL, Prometheus, Grafana, Telegraf | [README](../README.md#architecture-local), [controller](../controller/README.md), [docker](../docker/README.md) |
| [run-sequence](images/run-sequence.png) | One run from the browser through the API, RunManager and JMeter to the DCs, and how its results are stored | [README](../README.md#how-a-run-works), [controller](../controller/README.md) |
| [jmeter-plan](images/jmeter-plan.png) | The test plan's thread groups, their samplers and the Prometheus listener | [README](../README.md#what-it-measures), [jmeter](../jmeter/README.md), [samplers](../samplers/README.md) |
| [metrics-flow](images/metrics-flow.png) | Where the dashboard and the stored results get their numbers | [README](../README.md#where-the-numbers-come-from), [samplers](../samplers/README.md) |
| [kubernetes](images/kubernetes.png) | What the Helm chart deploys and how Flux deploys it | [README](../README.md#running-in-kubernetes), [chart](../charts/ad-loadtest/README.md) |
| [aws](images/aws.png) | The AWS lab: kind creates EKS, tofu-controller creates the Windows DCs, the chart tests them | [README](../README.md#aws), [infra/aws](../infra/aws/README.md) |

## Changing a diagram

Edit the `.mmd` file, then render it again:

```bash
make diagrams
```

This runs `scripts/render-diagrams.sh`, which uses the `minlag/mermaid-cli` image in Docker, so nothing needs installing. Each diagram is rendered once as SVG to find its natural size, then as a PNG at twice that size on a white background. Without that step mermaid-cli shrinks wide diagrams to fit its page and the text becomes unreadable. Shared settings, including the 18px font, are in `diagrams/config.json`.

Keep diagrams top-to-bottom and about 1,000 px wide or less at natural size: GitHub scales images down to the README column, so a wider diagram has smaller text. GitHub also renders Mermaid directly, so you can preview a change by pasting the source into a ```` ```mermaid ```` block.

Keep the diagrams in step with the code: they describe AD-loadtest 0.5.0.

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
| Personal Data Flag | No personal data. |
| Intended Audience | Engineers and stakeholders working on AD-loadtest; public repository |
| Known Limitations | Diagrams simplify the system and describe AD-loadtest 0.5.0; they may lag later changes. |
| Confidentiality Classification | PUBLIC |
| Version | v0.1 |

### Input Document Register

| Ref | Document Title | Document Type | Author / Source | Date | Classification | How Used |
|---|---|---|---|---|---|---|
| IDR-001 | README.md, docker-compose.yml, docker/prometheus/prometheus.yml | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Components, ports and scrape targets |
| IDR-002 | controller/…/runs/RunManager.java, RunStore.java, RunResults.java, metrics/ResourceMetrics.java | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Run sequence and stored results |
| IDR-003 | jmeter/ad-auth.jmx, samplers/…/metrics/*.java | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Test plan structure and metric names |
| IDR-004 | charts/ad-loadtest/templates, infra/aws/ad/main.tf, infra/aws/flux/ad.yaml | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Kubernetes and AWS diagrams |
| IDR-005 | Conversation with Paul Carlton | Conversation | Paul Carlton, Claude | 01 December 2026 | Internal | Request for documentation and diagrams |
