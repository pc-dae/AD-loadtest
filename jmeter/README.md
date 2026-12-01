CONFIDENTIALITY: PUBLIC
STATUS: DRAFT - UNREVIEWED

# JMeter test plan and target configuration

| File | Purpose |
|---|---|
| `ad-auth.jmx` | The test plan: LDAP, Kerberos, computer-account and NTLM logons against Active Directory |
| `lab.properties` | Target profile for the Compose lab's Samba DC, and the default load settings |
| `krb5.conf` | Kerberos configuration for the lab realm, used only with `kerberos.config=file` |

Compose mounts this directory read-only as `/config`. Any `*.properties` file here appears as a target profile in the web UI. The JMeter image also contains a copy of the plan, which the Helm chart uses.

![Test plan](../docs/images/jmeter-plan.png)

## Test plan structure

The plan takes all its settings from JMeter properties (`${__P(name,default)}`). Each sampler parameter that isn't set in the plan falls back to the JMeter property of the same name, so the plan itself only passes per-sample values such as the username.

The plan has four thread groups, which run in parallel. Each group has `<protocol>.threads` threads, ramps up over `rampup` seconds and loops until `duration` seconds have passed. A group with 0 threads doesn't run. On a sample error the thread carries on.

**One iteration of a thread group is one login attempt.**

| Thread group | Threads | Data set | Samplers, in order | Timer |
|---|---|---|---|---|
| **LDAP** | `ldap.threads` | Test users (`users.csv`) | Pacing (with Think time), `LDAP bind`, `LDAP authz (group in chain)` | |
| **Kerberos** | `kerberos.threads` | Test users (`users.csv`) | Pacing (with Think time), `Kerberos TGT (AS)`, `Kerberos service ticket (TGS)` | |
| **Computers** | `computer.threads` | Test computers (`computers.csv`) | Pacing (with Think time), `Computer Kerberos TGT (AS)`, `Computer Kerberos service ticket (TGS)` | |
| **NTLM** | `ntlm.threads` | Test users (`users.csv`) | Pacing (with Think time), `NTLM SMB session` | |

At plan level there's one listener, a **Prometheus metrics** backend listener.

### Elements

| Element | Class (from `ad-loadtest.jar`) | What it does |
|---|---|---|
| Test users / Test computers | JMeter CSV Data Set | Reads `username,password,authorised,profile,expect`, skipping the header. Shared by all threads and recycled at the end of the file |
| Pacing | `common.PacingSampler` | Not recorded. It spaces attempts to `<protocol>.rate` per second across the group's threads, and stops the group's threads once `<protocol>.iterations` attempts have started. With several generators, each takes its share of both. 0 means no limit |
| `LDAP bind` | `ldap.LdapBindSampler` | A new connection to the thread's DC (TCP and TLS included), then a simple bind as `user@ad.upnSuffix` |
| `LDAP authz (group in chain)` | `ldap.LdapAuthzSampler` | Checks whether the user is in `authz.groupDn`, directly or through nested groups (`LDAP_MATCHING_RULE_IN_CHAIN`). It binds as the user, or with `authz.bindAs=service` uses a long-lived connection as `authz.serviceUser`. It passes when the answer matches the `authorised` column |
| `Kerberos TGT (AS)` | `kerberos.KerberosTgtSampler` | AS-REQ/AS-REP, including the pre-authentication round trip, with no ticket cache. It keeps the TGT for the next sampler |
| `Kerberos service ticket (TGS)` | `kerberos.KerberosServiceTicketSampler` | TGS-REQ for `kerberos.spn` using that TGT, then builds the AP-REQ without sending it. AD assembles the PAC (group memberships) at this step |
| `Computer Kerberos …` | the same two Kerberos samplers | The same steps with a computer account (`LTPC00001$`…), as a machine does at boot and for Group Policy |
| `NTLM SMB session` | `ntlm.NtlmSmbSampler` | A new jCIFS context, an SMB2 session setup with NTLMSSP (NTLMv2), then a tree connect and listing of `smb.share` |
| Think time | JMeter Constant Timer | Waits `think.ms` milliseconds once per login attempt, before the Pacing step. It is a child of the Pacing sampler because JMeter runs a timer before **every** sampler in its scope; at thread-group level it ran two or three times per attempt (before 0.5.2) |
| Prometheus metrics | `metrics.PrometheusListener` | Serves live results on `prometheus.port` while the run is in progress. It stays up for `prometheus.lingerMs` after the end so Prometheus can collect the final counts |

Each sample uses a fresh connection or context, so every login reaches the DC.

### Transaction labels and outcomes

The sampler names are the transaction labels in the results file, the HTML report and the dashboard:

- `LDAP bind`
- `LDAP authz (group in chain)`
- `Kerberos TGT (AS)`
- `Kerberos service ticket (TGS)`
- `Computer Kerberos TGT (AS)`
- `Computer Kerberos service ticket (TGS)`
- `NTLM SMB session`

Samples for the profiles `heavy`, `deep`, `disabled`, `expired`, `computer` and `bad-password` get a suffix, for example `LDAP bind [heavy]`. Every computer sample is therefore labelled `… [computer]`. Set `label.byProfile=false` to keep one label per sampler.

Accounts with `expect=fail` (disabled and expired) and bad-password attempts are expected to be **rejected**:

- A rejection counts as a pass.
- An acceptance counts as a failure with code `UNEXPECTED_SUCCESS`.

Other failures carry a stable response code, such as `INVALID_CREDENTIALS`, `KDC_ERR_PREAUTH_FAILED`, `NT_STATUS_C000006D` or `UNEXPECTED_AUTHORISED`.

### Live metrics

| Metric | Labels | Meaning |
|---|---|---|
| `adlt_samples_total` | `transaction`, `result` (`ok`/`ko`) | Samples |
| `adlt_errors_total` | `transaction`, `code` | Failed samples by response code |
| `adlt_response_time_seconds` | `transaction` | Response-time histogram, with buckets from 1 ms to 30 s |
| `adlt_threads_active` | `generator` | Virtual users running on each load generator |
| `adlt_run_info` | `run`, `label` | 1 while the run is in progress, for dashboard annotations |

The PacingSampler also starts the load generator's JVM metrics endpoint on `worker.metrics.port`.

## Properties

`lab.properties` sets the values below. Values given with `-J` on the command line, or set by the web form, override them for one run.

### Target domain

| Property | Default | Meaning |
|---|---|---|
| `ad.host` | `dc1.lab.local` | DC, or several DCs comma-separated. Each thread sticks to one DC. Kerberos uses the first DC in the list as its KDC, and the list is rotated per load generator |
| `ad.domain` | `LAB` | NetBIOS domain for NTLM |
| `ad.realm` | `LAB.LOCAL` | Kerberos realm |
| `ad.upnSuffix` | `lab.local` | UPN suffix for LDAP binds |
| `ad.baseDn` | `DC=lab,DC=local` | Search base for the authorisation check |

### LDAP

| Property | Default | Meaning |
|---|---|---|
| `ldap.port` | `636` | LDAP port (the samplers default to 389 when `ldap.tls=false` and no port is set) |
| `ldap.tls` | `true` | LDAPS |
| `ldap.trustAll` | `true` | Accept any certificate. Against real DCs, set it to `false` and set `ldap.truststore` |
| `ldap.truststore` | not set | Trust store file for the DC certificates |
| `ldap.connectTimeoutMs` | `5000` | Connect timeout |
| `ldap.responseTimeoutMs` | `10000` | Response timeout |

### Authorisation

| Property | Default | Meaning |
|---|---|---|
| `authz.bindAs` | `user` | `user`: bind as each user and check their own membership. `service`: a long-lived service-account connection does the lookups, the usual application-server pattern |
| `authz.groupDn` | `CN=LT-Authorised,CN=Users,DC=lab,DC=local` | Group that grants access |
| `authz.serviceUser` | `svc-ltapp` | Service account for `authz.bindAs=service` |
| `authz.servicePassword` | `LoadTest-Passw0rd` | Its password |

### Kerberos and SMB

| Property | Default | Meaning |
|---|---|---|
| `kerberos.spn` | `ldap@dc1.lab.local` | Service for TGS samples, `service@host` form. It only has to exist in AD |
| `kerberos.config` | `generate` (built in) | `generate`: the samplers write a `krb5.conf` from `ad.host`. `file`: use the one given to the JVM |
| `kerberos.port` | `88` (built in) | KDC port in the generated `krb5.conf` |
| `kerberos.timeoutMs` | `5000` (built in) | `kdc_timeout` in the generated `krb5.conf` |
| `smb.share` | `netlogon` | Share for the NTLM tree connect |
| `smb.minVersion` / `smb.maxVersion` | `SMB202` / `SMB210` | SMB dialect range |
| `smb.port` | `445` (built in) | SMB port |
| `smb.connectTimeoutMs` / `smb.responseTimeoutMs` | `5000` / `10000` (built in) | SMB timeouts |

### Load profile

| Property | Default | Meaning |
|---|---|---|
| `users.csv` | `/data/users.csv` | Test users |
| `computers.csv` | `/data/computers.csv` | Test computer accounts |
| `ldap.threads` | `5` | LDAP threads. 0 disables the group |
| `kerberos.threads` | `5` | Kerberos threads |
| `ntlm.threads` | `5` | NTLM threads |
| `computer.threads` | `5` | Computer-account threads. The default has been 5 since 0.5.0; set it to 0 on a domain seeded before 0.3.0, which has no computer accounts |
| `rampup` | `10` | Ramp-up in seconds |
| `duration` | `120` | Run length in seconds |
| `think.ms` | `0` | Think time in milliseconds (see the Think time timer above) |

### Rate and attempts

| Property | Default | Meaning |
|---|---|---|
| `ldap.rate`, `kerberos.rate`, `ntlm.rate`, `computer.rate` | `0` | Target attempts per second for the whole run, across all load generators. 0 means as fast as the threads go. The rate is a ceiling, so give it enough threads (rate × response time, plus headroom) |
| `ldap.iterations`, `kerberos.iterations`, `ntlm.iterations`, `computer.iterations` | `0` | Total attempts for the run. 0 means until `duration` ends. The run ends on the count or on `duration`, whichever comes first |

### Failure testing

| Property | Default | Meaning |
|---|---|---|
| `badPassword.percent` | `0` | Percentage of attempts sent with a wrong password. They're labelled `[bad-password]` and expected to be rejected. The decision is made once per iteration, so both samplers in the iteration agree |
| `badPassword.maxPerUser` | `0` | Cap on bad attempts per user in a run, per load generator. 0 means no cap. Keep it below the lockout threshold on domains with lockout |

### Metrics and labels

| Property | Default | Meaning |
|---|---|---|
| `prometheus.port` | `9270` | Live results endpoint |
| `prometheus.lingerMs` | `7000` (built in) | How long the endpoint stays up after the run |
| `worker.metrics.port` | `9271` | Load-generator JVM CPU and memory endpoint |
| `label.byProfile` | `true` (built in) | Add `[profile]` to sample labels |

The controller and the generator start-up set `run.id`, `run.label`, `generator.index` and `generator.count`. Don't set them in a profile.

To point the plan at another domain, copy `lab.properties` and change the target, LDAP, authorisation and SPN settings. Then pass the copy with `PROPS=` or pick it in the web UI.

## Running from the command line

The Makefile runs JMeter non-GUI in the `jmeter` Compose service, against the lab started with `make up`:

```bash
make smoke                      # 30 s, 1 s ramp-up, 1 thread per protocol
make test                       # 120 s, 10 s ramp-up, 5 threads per protocol
make test DURATION=300 LDAP_THREADS=20 KERBEROS_THREADS=20 NTLM_THREADS=10 COMPUTER_THREADS=0
make test EXTRA="-Jkerberos.rate=33.4 -Jkerberos.iterations=10000 -JbadPassword.percent=5"
make test PROPS=my-domain.properties
```

| Variable | Default | JMeter property |
|---|---|---|
| `PROPS` | `lab.properties` | Profile file in `jmeter/` (`-q`) |
| `DURATION` | `120` | `duration` |
| `RAMPUP` | `10` | `rampup` |
| `LDAP_THREADS`, `KERBEROS_THREADS`, `NTLM_THREADS`, `COMPUTER_THREADS` | `5` each | `<protocol>.threads` |
| `RUN_ID` | current time, `YYYYMMDD-HHMMSS` | results directory name |
| `EXTRA` | empty | any further JMeter arguments |

`make test` rebuilds the image first, so sampler changes are picked up. The run gets the network alias `jmeter`, which Prometheus scrapes, so the Grafana dashboard shows it live.

### Results

Each run writes to `results/<run id>/`:

| Path | Contents |
|---|---|
| `results.jtl` | Every sample (JMeter CSV results) |
| `jmeter.log` | JMeter log |
| `report/index.html` | JMeter HTML dashboard report, with exact percentiles |

Runs started from the web UI use the same layout under the controller's results directory. The controller also stores the per-transaction statistics in PostgreSQL.

## Editing in the JMeter GUI

1. Install JMeter 5.6.3 (`brew install jmeter`).
2. Build the samplers with `make build` and copy `samplers/target/ad-loadtest.jar` into JMeter's `lib/ext`.
3. Open `jmeter/ad-auth.jmx`. The plan's elements have comments explaining them.

Save changes to the `.jmx`, and run tests with `make test` or the web UI rather than from the GUI.

To try a sampler from the GUI against the Compose lab, the DC is published on loopback, and properties can be passed on the command line, for example:

```bash
jmeter -t jmeter/ad-auth.jmx -q jmeter/lab.properties -Jad.host=127.0.0.1 \
  -Jldap.port=1636 -Jkerberos.port=1088 -Jsmb.port=1445 \
  -Jusers.csv=data/users.csv -Jcomputers.csv=data/computers.csv
```

The ports are LDAP 1389, LDAPS 1636, Kerberos 1088 and SMB 1445. They're remapped because macOS uses port 88 for its own KDC.

## `krb5.conf`

This file is passed to the JVM as `java.security.krb5.conf` through `KRB5_CONF` in the image. By default the Kerberos samplers ignore it: they generate an equivalent file from `ad.host` (`kerberos.config=generate`) so the KDC list follows the run's target DCs. It's used as it is only with `kerberos.config=file`.

Both the file and the generated configuration have these settings:

- No DNS or reverse lookups, so the realm and KDCs come only from the configuration.
- TCP only (`udp_preference_limit = 1`), because AD tickets carry a PAC and often exceed a UDP datagram.
- A 5-second KDC timeout and one retry.
- AES encryption types only.

The Helm chart renders its own `krb5.conf` from `domain.realm` and the DC list.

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
| IDR-001 | jmeter/ad-auth.jmx | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Thread groups, samplers, timers, listener, labels |
| IDR-002 | jmeter/lab.properties | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Properties and defaults |
| IDR-003 | jmeter/krb5.conf | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Kerberos configuration |
| IDR-004 | samplers/src/main/java/… (Params, PacingSampler, Generators, UserProfile, LDAP, Kerberos, NTLM samplers, PrometheusListener) | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Sampler behaviour, built-in property defaults, metrics |
| IDR-005 | Makefile | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Command-line targets and variables |
| IDR-006 | controller/…/runs/RunManager.java, RunRequest.java | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Web runs' command line and results layout |
| IDR-007 | README.md | Documentation | pc-dae/AD-loadtest | 01 December 2026 | Public | Overall context |
| IDR-008 | Conversation with Paul Carlton | Conversation | Paul Carlton, Claude | 01 December 2026 | Internal | Request for documentation and comments |
