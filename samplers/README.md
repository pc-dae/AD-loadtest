CONFIDENTIALITY: PUBLIC
STATUS: DRAFT - UNREVIEWED

# AD-loadtest JMeter samplers

This module holds the custom Java code that JMeter runs during an AD-loadtest run. It builds `ad-loadtest.jar`, which goes in JMeter's `lib/ext` directory. It contains:

- **Protocol samplers** that perform real logons against Active Directory domain controllers: LDAP(S) simple bind, LDAP nested-group authorisation, Kerberos TGT (AS exchange), Kerberos service ticket (TGS exchange) and NTLMv2 over SMB2.
- **Pacing**, which caps each protocol's attempt rate and total attempts for a run.
- **User-profile logic**, which knows which logins should succeed and which should be refused, so expected rejections (disabled or expired accounts, deliberate bad passwords) count as passes.
- **Metrics**: a JMeter backend listener that serves live results to Prometheus, and a small endpoint for each load generator's own CPU and memory.

The test plan that wires these together is [`../jmeter/ad-auth.jmx`](../jmeter/ad-auth.jmx). The top-level [README](../README.md) covers how to run it.

## Package layout

All classes are under `src/main/java/io/github/pcdae/adloadtest/`.

| Package | Class | Role |
|---|---|---|
| `common` | `PacingSampler` | First step of every iteration. Applies `<protocol>.rate` and `<protocol>.iterations`, then records nothing. Also starts `WorkerMetrics`. |
| `common` | `UserProfile` | Reads the CSV `profile` and `expect` columns, decides bad-password attempts, labels samples by profile, and turns "accepted" or "rejected" into pass or fail. |
| `common` | `Results` | Fills in a `SampleResult` (timer, success flag, response code and message) the same way in every sampler. |
| `common` | `Params` | Reads a sampler parameter, falling back to the JMeter property of the same name, then to a default. |
| `common` | `Generators` | Divides run-wide rates and totals between load generators, and assigns each thread a domain controller from `ad.host`. |
| `ldap` | `LdapBindSampler` | "LDAP bind": new connection plus simple bind as the user. |
| `ldap` | `LdapAuthzSampler` | "LDAP authz (group in chain)": nested-group membership check against `authz.groupDn`. |
| `ldap` | `LdapSupport` | Per-thread LDAP connection settings (DC, port, TLS trust, timeouts) and LDAP error-code mapping. Package-private. |
| `kerberos` | `KerberosTgtSampler` | "Kerberos TGT (AS)" and "Computer Kerberos TGT (AS)": JAAS login that gets a TGT. |
| `kerberos` | `KerberosServiceTicketSampler` | "Kerberos service ticket (TGS)" and "Computer Kerberos service ticket (TGS)": service ticket for `kerberos.spn` using the thread's TGT. |
| `kerberos` | `KerberosSupport` | Generates the JVM's krb5.conf, holds the in-code JAAS configuration, and passes the TGT between the two Kerberos samplers. Package-private. |
| `ntlm` | `NtlmSmbSampler` | "NTLM SMB session": NTLMv2 session setup, tree connect and listing of `smb.share`. |
| `metrics` | `PrometheusListener` | Backend listener serving `adlt_*` result metrics on port 9270. |
| `metrics` | `WorkerMetrics` | JVM and process metrics for the load generator on port 9271. |

## How JMeter uses the samplers

![JMeter plan: thread groups and samplers](../docs/images/jmeter-plan.png)

### The test plan

Each protocol has its own thread group in `jmeter/ad-auth.jmx`. Every thread group reads a CSV file, runs a pacing step, then runs one or two protocol samplers. Each sampler is a JMeter **Java Request** whose `classname` names a class in this module. One iteration of a thread group is one **login attempt**.

| Thread group | Threads property | CSV | Pacing `protocol` | Samplers, in order |
|---|---|---|---|---|
| LDAP | `ldap.threads` | `users.csv` | `ldap` | `LdapBindSampler` ("LDAP bind"), `LdapAuthzSampler` ("LDAP authz (group in chain)") |
| Kerberos | `kerberos.threads` | `users.csv` | `kerberos` | `KerberosTgtSampler` ("Kerberos TGT (AS)"), `KerberosServiceTicketSampler` ("Kerberos service ticket (TGS)") |
| Computers | `computer.threads` | `computers.csv` | `computer` | `KerberosTgtSampler` ("Computer Kerberos TGT (AS)"), `KerberosServiceTicketSampler` ("Computer Kerberos service ticket (TGS)") |
| NTLM | `ntlm.threads` | `users.csv` | `ntlm` | `NtlmSmbSampler` ("NTLM SMB session") |

Both CSV files have the columns `username,password,authorised,profile,expect` and are shared by all threads (`shareMode.all`), recycling at the end of the file. Each thread group's Pacing sampler has a constant "Think time" timer (`think.ms`) as its child, so the pause happens once per login attempt. The test plan also has one Backend Listener, "Prometheus metrics", which uses `PrometheusListener`.

The Computers thread group uses the same Kerberos samplers as the Kerberos group. Only the accounts differ: machine accounts such as `LTPC00001$`.

### The JavaSamplerClient lifecycle

Every sampler extends JMeter's `AbstractJavaSamplerClient`. JMeter creates **one instance per thread** for each Java Request, then calls:

| Method | When | What these samplers do there |
|---|---|---|
| `getDefaultParameters()` | When the sampler is added in the JMeter GUI | Lists the parameters and their defaults. Shared settings default to `${__P(name,default)}` (see `Params.addPropertyBacked`). |
| `setupTest(ctx)` | Once per thread, when the thread starts | Reads settings that don't change during the run: the thread's DC, ports, TLS trust, realm, the jCIFS configuration. Kerberos also writes the krb5.conf here. |
| `runTest(ctx)` | Once per iteration | Performs one logon and returns a `SampleResult`. |
| `teardownTest(ctx)` | Once per thread, when the thread ends | Closes long-lived state: the service-account LDAP connection, the thread's Kerberos login. |

Because each thread has its own instance, instance fields (for example the service-account connection in `LdapAuthzSampler`) need no locking. State that must be shared across threads is static and thread-safe: the pacing gates, the bad-password counters, the krb5.conf state and the worker metrics server.

### Parameters and JMeter properties

The test plan passes only the per-row CSV values to the samplers: `username`, `password`, `profile`, `expect` and, for LDAP authorisation, `authorised`. Every other setting is read with `Params.get(ctx, name, default)`, which tries the following in order:

1. The Java Request parameter `name`, if present and not blank.
2. The JMeter property `name`, from `jmeter/lab.properties`, a `-J` option or the controller.
3. The default in the code.

Pointing the samplers at another domain therefore needs a different properties file, not a different test plan. A few settings (`generator.*`, `badPassword.*`, `label.byProfile`, `worker.metrics.port`, `run.*`) are read only as JMeter properties. See [Configuration reference](#configuration-reference) for the full list.

## Protocol flows

Every sampler opens a **new connection or context for each sample**. Nothing is cached between samples, so each sample is a full logon that reaches the DC. The only exception is the optional service-account mode of the LDAP authorisation check, which models an application server's long-lived connection.

Each thread is pinned to one DC from `ad.host` (see [Multiple DCs and load generators](#multiple-dcs-and-load-generators)).

### LDAP bind (`LdapBindSampler`)

1. Start the timer.
2. Open a TCP connection to the thread's DC on `ldap.port` (636 with `ldap.tls=true`, the default, otherwise 389). With TLS this is LDAPS, so the TLS handshake happens on connect.
3. Send a simple bind. A bare user name gets `@<ad.upnSuffix>` appended. UPNs (`user@domain`), DNs and `DOMAIN\user` names are sent as they are.
4. Close the connection. The sample time covers connect, handshake and bind.

| Outcome | Reported as |
|---|---|
| Bind succeeds | Accepted, code `SUCCESS` |
| `invalidCredentials` (49) | Rejected, code `INVALID_CREDENTIALS`. AD returns this for a wrong password and for disabled or expired accounts. |
| Any other LDAP result (timeout, connect error, server down) | Failure, with the LDAP result name as the code (for example `CONNECT_ERROR`) |

Connections use UnboundID's synchronous mode, which avoids a background reader thread per connection. That matters when a connection is opened for every sample.

### LDAP authorisation (`LdapAuthzSampler`)

The check asks AD whether the user is authorised, using one subtree search under `ad.baseDn` with this filter:

- `objectClass=user` and `sAMAccountName=<user>`
- `memberOf:1.2.840.113556.1.4.1941:=<authz.groupDn>`, using `LDAP_MATCHING_RULE_IN_CHAIN`, so membership through any depth of nested groups counts. This is the expensive query that AD-backed applications typically run.
- not disabled: `userAccountControl` doesn't have the `ACCOUNTDISABLE` bit (2) set, tested with `LDAP_MATCHING_RULE_BIT_AND`
- not expired: `accountExpires` is 0, is `Long.MAX_VALUE` ("never"), or is at least the current time as a Windows FILETIME

The search requests no attributes (`1.1`) and at most one entry. The user is authorised if an entry comes back.

`authz.bindAs` selects how the check connects:

| Mode | Per sample | Timed |
|---|---|---|
| `user` (default) | New connection, bind as the user (as in LDAP bind), then the search as that user, then close | Connect, handshake, bind and search |
| `service` | Search over the thread's long-lived connection, bound once as `authz.serviceUser` / `authz.servicePassword`. After an LDAP error the connection is dropped and reopened on the next sample. | The search, plus any reconnect and bind |

Outcomes:

| Situation | Reported as |
|---|---|
| User-mode bind returns `invalidCredentials` | Rejected, code `INVALID_CREDENTIALS` |
| User-mode bind succeeds for a profile that expects rejection | Failure, `UNEXPECTED_SUCCESS`. The search is skipped. |
| Search result matches the CSV `authorised` column | Pass, code `AUTHORISED` or `DENIED` |
| Search result doesn't match | Failure, `UNEXPECTED_AUTHORISED` or `UNEXPECTED_DENIED` |
| Any other LDAP error | Failure, LDAP result name |

In service mode the user's password is not used, so disabled and expired users are judged only by the search, which returns `DENIED` for them as their CSV rows expect.

### Kerberos TGT (`KerberosTgtSampler`)

1. In `setupTest`, `KerberosSupport.configure` makes sure the JVM uses a krb5.conf for `ad.realm` whose KDCs are the DCs in `ad.host` (see below).
2. In `runTest`, the principal is the user name with `@<ad.realm>` appended unless it already has a realm. Machine accounts keep their `$`, for example `LTPC00001$@LAB.LOCAL`.
3. A new JAAS `LoginContext` runs `Krb5LoginModule`, which performs the AS exchange with the KDC, including the pre-authentication round trip. The JAAS configuration is built in code and switches off the ticket cache, so every login goes to the KDC.
4. On success the timer stops, the thread's previous login is logged out, and the new `LoginContext` is stored in a JMeter thread variable for the service ticket sampler.

| Outcome | Reported as |
|---|---|
| TGT issued | Accepted, code `TGT_ISSUED` |
| `LoginException` whose message ends in a KDC error number, e.g. `(24)` | Rejected, code from the table below, or `KDC_ERR_<n>` for other numbers |
| Any other error (no KDC reachable, timeout) | Failure, root exception class name |

On any failure the thread's stored login is cleared, so the following service ticket sample reports `NO_TGT` rather than reusing an old ticket.

| KDC error | Code | Typical cause on AD |
|---|---|---|
| 6 | `KDC_ERR_C_PRINCIPAL_UNKNOWN` | No such account |
| 12 | `KDC_ERR_POLICY` | Policy refused the logon |
| 14 | `KDC_ERR_ETYPE_NOSUPP` | No common encryption type |
| 18 | `KDC_ERR_CLIENT_REVOKED` | Account disabled, expired or locked out |
| 23 | `KDC_ERR_KEY_EXPIRED` | Password expired |
| 24 | `KDC_ERR_PREAUTH_FAILED` | Wrong password |
| 37 | `KRB_AP_ERR_SKEW` | Clock skew between generator and DC |
| 68 | `KDC_ERR_WRONG_REALM` | Wrong realm |

#### The generated krb5.conf

Java reads one Kerberos configuration for the whole process. `KerberosSupport` writes a temporary krb5.conf, sets `java.security.krb5.conf` to it, and asks the next login to reload it (`refreshKrb5Config=true` once). It is only rewritten when its content changes. The file:

- lists every DC in `ad.host` as a KDC on `kerberos.port`, starting at a different DC on each load generator, because Java always tries the first KDC and only fails over to the next
- turns off DNS lookups and host-name canonicalisation, so only the listed DCs are used
- forces TCP (`udp_preference_limit = 1`), because AD tickets carry a PAC and often don't fit in a UDP datagram
- sets `kdc_timeout` from `kerberos.timeoutMs`, with a single retry
- allows AES256 and AES128 only
- maps the `ad.upnSuffix` DNS domain to the realm

Set `kerberos.config=file` to skip all this and use the krb5.conf already named by `java.security.krb5.conf`.

### Kerberos service ticket (`KerberosServiceTicketSampler`)

1. Fetch the thread's `LoginContext` stored by the TGT sampler in the same iteration. If there is none, report a rejection with code `NO_TGT`. That is a pass when the TGT was rightly refused (disabled, expired or bad-password attempt), and a failure otherwise.
2. Remove every ticket except the TGT (`krbtgt/...`) from the Subject. Java would otherwise reuse the service ticket from the previous sample and never contact the KDC.
3. As that Subject (`Subject.callAs`), create a GSS-API Kerberos context for `kerberos.spn` (a host-based name such as `ldap@dc1.lab.local`) and call `initSecContext` once, with mutual authentication and delegation off. The JDK sends the TGS-REQ, receives the service ticket and builds the AP-REQ. On AD the TGS step is where the PAC, with the user's group memberships, is assembled.
4. Dispose of the context. The AP-REQ is never sent to a service.

| Outcome | Reported as |
|---|---|
| Ticket obtained | Accepted, code `TICKET_ISSUED`. The message includes the AP-REQ size, which grows with group membership (see the "heavy" profile). |
| GSS-API error | Failure, `GSS_` plus the major status text, e.g. `GSS_NO_VALID_CREDENTIALS_PROVIDED` |
| Other error | Failure, root exception class name |

A refusal at the TGS step counts as a failure for every profile, because the user already holds a valid TGT.

### NTLM over SMB2 (`NtlmSmbSampler`)

1. In `setupTest`, build the URL `smb://<thread's DC>[:smb.port]/<smb.share>/` and a jCIFS-ng configuration: SMB dialects `smb.minVersion` to `smb.maxVersion` (default SMB 2.0.2 to 2.1), DNS-only name resolution, and connect and response timeouts.
2. In `runTest`, create a new jCIFS `BaseContext` with NTLM credentials `ad.domain\username`. A new context has its own connection pool, so no session is reused between samples.
3. List the share. jCIFS connects, negotiates SMB2, runs the NTLMSSP session setup (NEGOTIATE, CHALLENGE, AUTHENTICATE), tree-connects to the share and lists it. The DC validates the NTLMv2 response itself, which exercises the same Netlogon path as NTLM pass-through from an application server.
4. Close the context after the result has been recorded, so closing isn't timed.

| Outcome | Reported as |
|---|---|
| Listing succeeds | Accepted, code `SUCCESS` |
| `SmbAuthException`, or an NT status in the logon-rejected set | Rejected, code `NT_STATUS_<hex>` |
| Other `SmbException` | Failure, code `NT_STATUS_<hex>` |
| Any other error | Failure, root exception class name |

The logon-rejected set covers `LOGON_FAILURE` (`C000006D`), `WRONG_PASSWORD`, `NO_SUCH_USER`, `ACCOUNT_RESTRICTION`, `INVALID_LOGON_HOURS`, `INVALID_WORKSTATION`, `PASSWORD_EXPIRED`, `ACCOUNT_DISABLED`, `ACCOUNT_EXPIRED`, `PASSWORD_MUST_CHANGE` and `ACCOUNT_LOCKED_OUT`. The explicit list is needed because jCIFS raises `SmbAuthException` for only some of them (not `ACCOUNT_EXPIRED`, for example).

## Results and error codes

All samplers fill in their `SampleResult` through `Results`:

- `Results.start()` creates a text result and starts the timer.
- `Results.ok(...)` and `Results.fail(...)` stop the timer (unless the sampler already did), set success or failure, and set the **response code** and **response message**. The message is also stored as the response data.
- `Results.codeFor(t)` turns an unexpected exception into the simple class name of its root cause, for example `SocketTimeoutException`.

The response code is deliberately short and low-cardinality: it becomes a Prometheus label and a grouping key in the JMeter report, so it never contains user names or other per-sample values. The details go in the response message.

| Code | Samplers | Meaning |
|---|---|---|
| `SUCCESS` | LDAP bind, NTLM, LDAP authz (user mode) | Credentials accepted |
| `TGT_ISSUED`, `TICKET_ISSUED` | Kerberos | TGT or service ticket obtained |
| `AUTHORISED`, `DENIED` | LDAP authz | Authorisation answer, matching the CSV |
| `UNEXPECTED_AUTHORISED`, `UNEXPECTED_DENIED` | LDAP authz | Authorisation answer that contradicts the CSV |
| `UNEXPECTED_SUCCESS` | All | A login that should have been refused was accepted |
| `INVALID_CREDENTIALS` and other LDAP result names | LDAP | From the LDAP result code |
| `KDC_ERR_*`, `KRB_AP_ERR_SKEW` | Kerberos TGT | From the KDC error |
| `NO_TGT` | Kerberos service ticket | The TGT step in this iteration didn't get a TGT |
| `GSS_*` | Kerberos service ticket | GSS-API major status |
| `NT_STATUS_<hex>` | NTLM | NT status from the DC or jCIFS |
| Exception class name | All | An error that isn't an answer from the directory |

A rejection that was expected is a **pass** but keeps the directory's code (for example a successful sample with code `KDC_ERR_CLIENT_REVOKED` for a disabled user), so the report can still show what the DC said.

## User profiles and expected outcomes

`UserProfile` decides what a correct answer from the directory looks like for each sample.

### Accepted or rejected

Each sampler classifies the directory's answer as **accepted** or **rejected**, and leaves everything else (timeouts, network errors, protocol errors) as a plain failure. `UserProfile` then decides the result:

| Directory answer | `expect=ok` | `expect=fail` or bad-password attempt |
|---|---|---|
| Accepted | Pass | Failure, `UNEXPECTED_SUCCESS` |
| Rejected | Failure | Pass ("rejected as expected") |
| Other error | Failure | Failure |

So the error rate measures real failures only. Disabled and expired test accounts have `expect=fail` in the CSV.

### Profiles and sample labels

The CSV `profile` column describes the account: `standard`, `nested`, `deep`, `heavy`, `disabled`, `expired` or, in `computers.csv`, `computer`. The top-level README describes how each is set up in the directory.

Samples for the profiles worth comparing (`heavy`, `deep`, `disabled`, `expired`, `computer` and `bad-password`) are relabelled `<sampler name> [<profile>]`, for example `LDAP bind [heavy]`. They then appear as separate transactions in the report and on the dashboard. Set `label.byProfile=false` to keep one label per sampler.

If an older CSV lacks the `profile` or `expect` column, JMeter leaves the reference unresolved (`${profile}`). `UserProfile` treats that as the defaults: `standard` and `ok`.

### Bad-password attempts

With `badPassword.percent` above 0, that percentage of iterations (chosen at random) use a wrong password: the CSV password with `-wrong` appended. Such an attempt:

- is decided once per iteration by the first sampler that asks, and stored in thread variables with the iteration number, so every sampler in the iteration agrees (for example, LDAP bind and LDAP authz both use the wrong password)
- takes the profile `bad-password` and always expects rejection, whatever the account's own profile
- applies to every thread group, including Computers

`badPassword.maxPerUser` caps the bad attempts per account (case-insensitive) within a run on one load generator. Once an account reaches the cap, later attempts chosen as bad use the right password instead. On a domain with an account lockout policy, set it below the lockout threshold. The counts reset when a new run starts, recognised by JMeter's test start time. The counter is per JVM, so with several generators each one counts separately.

## Pacing

`PacingSampler` is the first step of each thread group's iteration. Its sample is marked as ignored, so it never appears in the results file, the report or the metrics. It reads two run-wide figures for its `protocol` (`ldap`, `kerberos`, `computer` or `ntlm`):

| Property | Meaning | 0 (default) |
|---|---|---|
| `<protocol>.rate` | Maximum attempts started per second, across all the group's threads | No rate limit |
| `<protocol>.iterations` | Total attempts in the run | No limit; the run ends on `duration` |

Both are first divided between load generators (see below). All threads of a protocol on one generator share a single `Gate`, held in a static map keyed by protocol and test start time. Gates from earlier runs are removed, because a JMeter server's JVM survives between runs.

### Attempt limit

Each iteration increments an atomic counter. Once the counter passes the limit, the pacing sample tells JMeter to skip the rest of the iteration and stop the thread. When every thread has stopped, the thread group finishes, so the run ends on the count or on `duration`, whichever comes first. An attempt counts as soon as it starts.

### Rate

The interval between attempts is `1 s / rate`, for example 29.94 ms for 33.4 attempts per second. The gate keeps the time of the next free slot. Each thread atomically (with compare-and-set) claims `slot = max(next free slot, now)`, moves the next free slot one interval on, and sleeps until its slot.

Taking the later of "next free slot" and "now" means slots that went unused while all threads were busy are dropped, not replayed. When the threads can't keep up, the run falls behind instead of bursting to catch up, so the rate is a ceiling. To reach it, the group needs enough threads: roughly the rate multiplied by the typical response time of one iteration, plus headroom.

If the wait is interrupted (for example when a run is stopped), the attempt is skipped.

### Example

`kerberos.rate=33.4` with `kerberos.iterations=10000` and `duration=330` starts one Kerberos attempt (TGT plus service ticket) about every 30 ms, stops after 10,000 attempts (about 300 s), and leaves 30 s of slack.

## Multiple DCs and load generators

`Generators` handles both kinds of spreading.

**Load generators.** In distributed mode every JMeter server runs the whole plan. The controller sends `generator.count` with the run, and each server is started with its own `generator.index` (0, 1, ...). A single JMeter is generator 0 of 1.

- Rates are divided equally: `rate / count`.
- Totals are divided so the parts add up exactly: `total / count`, plus one for each of the first `total % count` generators. For example, 10 attempts over 3 generators gives 4, 3 and 3.

**Domain controllers.** `ad.host` may list several DCs, separated by commas.

- LDAP and NTLM: each thread uses DC number `(thread number + generator index) mod number of DCs`, and keeps it for the whole run, as a Windows client keeps the DC its locator chose. Thread numbers count from 0 within each thread group.
- Kerberos: the krb5.conf lists the DCs starting at position `generator index mod number of DCs`. Java sends all of a JVM's Kerberos traffic to the first KDC, so Kerberos spreads per generator, not per thread.

## Metrics

![From samples to Prometheus metrics and Grafana panels](../docs/images/metrics-flow.png)

### Run results (`PrometheusListener`, port 9270)

The "Prometheus metrics" Backend Listener receives every recorded sample and updates these metrics. In distributed mode the listener runs in the JMeter client, which receives every generator's samples, so one endpoint covers the whole run.

| Metric | Type | Labels | Meaning |
|---|---|---|---|
| `adlt_samples_total` | Counter | `transaction`, `result` (`ok` or `ko`) | Samples by outcome |
| `adlt_errors_total` | Counter | `transaction`, `code` | Failed samples by response code (`none` if the code is blank) |
| `adlt_response_time_seconds` | Histogram (`_bucket`, `_sum`, `_count`) | `transaction` | Sample time. Buckets 1 ms, 2.5 ms, 5 ms, 10 ms, 25 ms, 50 ms, 100 ms, 250 ms, 0.5 s, 1 s, 2.5 s, 5 s, 10 s, 30 s |
| `adlt_threads_active` | Gauge | `generator` | Active JMeter threads on each load generator, taken from the most recent sample's thread count |
| `adlt_run_info` | Gauge | `run`, `label` | 1 while the run is in progress, 0 after. Used for dashboard annotations. |

Label values:

- `transaction` is the sample label: the sampler's name in the test plan, plus any profile suffix, for example `Kerberos TGT (AS) [disabled]`.
- `generator` is the host-name prefix of a remote sample's thread name (`gen1` in `gen1-LDAP 1-3`), or `local` for samples taken in the same JVM.
- `run` and `label` come from the `run.id` and `run.label` properties set by the controller. Runs started without them (such as `make test`) report `run="cli"`.

A new registry and HTTP server are created for each run, so the counters start at zero. At the end of the run the listener sets `adlt_run_info` to 0, clears the thread gauge, and keeps serving for `prometheus.lingerMs` (default 7 s) so Prometheus can scrape the final counts before the endpoint closes.

Percentiles on the dashboard are estimated from the histogram buckets. The JMeter HTML report and the per-transaction results the controller stores have exact percentiles.

### Load-generator resources (`WorkerMetrics`, port 9271)

`PacingSampler.setupTest` calls `WorkerMetrics.ensureStarted()`, so the first thread on every JVM that runs samplers (the controller's or CLI JMeter and each JMeter server) starts an HTTP endpoint on `worker.metrics.port`. It serves the Prometheus Java client's standard JVM and process metrics. The dashboard and the controller use `process_cpu_seconds_total` and `jvm_memory_used_bytes` to check whether a generator was saturated during a run. The endpoint stays up for the life of the JVM, across runs. If the port is already taken, a warning is logged and the run continues without it. Set `worker.metrics.port=0` to disable it.

## Configuration reference

Unless stated otherwise, each setting can be a sampler parameter or a JMeter property (see [Parameters and JMeter properties](#parameters-and-jmeter-properties)). The defaults are the ones in the code. `jmeter/lab.properties` sets the lab values.

| Setting | Default | Used by |
|---|---|---|
| `ad.host` | `dc1.lab.local` | All protocol samplers: DC or comma-separated DCs |
| `ad.domain` | `LAB` | NTLM: NetBIOS domain name |
| `ad.realm` | `LAB.LOCAL` | Kerberos: realm |
| `ad.upnSuffix` | `lab.local` (LDAP); realm in lower case (Kerberos) | LDAP bind names; krb5.conf `domain_realm` mapping |
| `ad.baseDn` | `DC=lab,DC=local` | LDAP authz search base |
| `ldap.tls` | `true` | LDAPS rather than plain LDAP |
| `ldap.port` | 636 with TLS, 389 without | LDAP |
| `ldap.trustAll` | `true` | Trust any server certificate |
| `ldap.truststore` | empty | Truststore file, used only when `ldap.trustAll=false` |
| `ldap.connectTimeoutMs`, `ldap.responseTimeoutMs` | 5000, 10000 | LDAP |
| `authz.groupDn` | `CN=LT-Authorised,CN=Users,DC=lab,DC=local` | LDAP authz group |
| `authz.bindAs` | `user` | `user` or `service` |
| `authz.serviceUser`, `authz.servicePassword` | `svc-ltapp`, empty | LDAP authz in service mode |
| `kerberos.spn` | `ldap@dc1.lab.local` | Kerberos service ticket target, `service@host` |
| `kerberos.config` | `generate` | `file` uses an existing krb5.conf |
| `kerberos.port` | 88 | KDC port in the generated krb5.conf |
| `kerberos.timeoutMs` | 5000 | `kdc_timeout` in the generated krb5.conf |
| `smb.share` | `netlogon` | NTLM share to list |
| `smb.port` | 445 | NTLM |
| `smb.minVersion`, `smb.maxVersion` | `SMB202`, `SMB210` | NTLM SMB dialects |
| `smb.connectTimeoutMs`, `smb.responseTimeoutMs` | 5000, 10000 | NTLM |
| `<protocol>.rate`, `<protocol>.iterations` | 0, 0 | Pacing (0 = no limit) |
| `generator.index`, `generator.count` | 0, 1 | Property only. Load-generator split |
| `badPassword.percent`, `badPassword.maxPerUser` | 0, 0 | Property only. Bad-password attempts (0 = none, or no cap) |
| `label.byProfile` | `true` | Property only. Per-profile sample labels |
| `prometheus.port`, `prometheus.lingerMs` | 9270, 7000 | Prometheus listener (listener parameters backed by these properties) |
| `worker.metrics.port` | 9271 | Property only. Worker metrics endpoint (0 = off) |
| `run.id`, `run.label` | `cli`, empty | Property only. `adlt_run_info` labels |

The thread counts, ramp-up, duration, think time and CSV paths are read by the test plan itself, not by this module.

## Building and testing

The module is part of the Maven reactor in the repository root (Java 21, JMeter 5.6.3, Prometheus Java client 1.10.0).

```bash
make build                          # whole reactor: samplers and controller
mvn -B -pl samplers package         # samplers only, from the repository root
```

The output is `samplers/target/ad-loadtest.jar`, a shaded jar that bundles the UnboundID LDAP SDK, jCIFS-ng and the Prometheus client. JMeter and SLF4J are `provided`, because JMeter supplies them. BouncyCastle (pulled in by jCIFS-ng) is relocated to `io.github.pcdae.adloadtest.shaded.bouncycastle` so it can't clash with the copy JMeter ships. The JMeter Docker image (`docker/jmeter/Dockerfile`) builds the jar itself and copies it to `lib/ext`.

The module has no unit tests of its own. To check a change end to end against the lab DC:

```bash
make up          # lab DC, Prometheus, Grafana and the controller
make smoke       # 30 s, one thread per protocol
```

Then look at `results/<run id>/report/index.html` and the Grafana dashboard. To edit the test plan in the JMeter GUI, copy `ad-loadtest.jar` into your JMeter's `lib/ext` and open `jmeter/ad-auth.jmx`.

### Adding a sampler

1. Extend `AbstractJavaSamplerClient`. Read fixed settings with `Params` in `setupTest`, and keep per-sample state local to `runTest`.
2. In `runTest`, call `UserProfile.from(ctx)`, start the result with `profile.start()`, and use `profile.password(ctx)` for the password.
3. Classify the directory's answer: `profile.accepted(...)` or `profile.rejected(...)`. Send every other error to `Results.fail(...)` with a short, stable code.
4. Add a Java Request with the class name to `jmeter/ad-auth.jmx`, after the thread group's pacing step.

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
| IDR-001 | `samplers/src/main/java/.../common/*.java` (PacingSampler, UserProfile, Results, Params, Generators) | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Pacing, profile, result and parameter behaviour |
| IDR-002 | `samplers/src/main/java/.../ldap/*.java` (LdapBindSampler, LdapAuthzSampler, LdapSupport) | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | LDAP protocol flows and error mapping |
| IDR-003 | `samplers/src/main/java/.../kerberos/*.java` (KerberosTgtSampler, KerberosServiceTicketSampler, KerberosSupport) | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Kerberos flows, krb5.conf generation, KDC error codes |
| IDR-004 | `samplers/src/main/java/.../ntlm/NtlmSmbSampler.java` | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | NTLM flow and NT status mapping |
| IDR-005 | `samplers/src/main/java/.../metrics/*.java` (PrometheusListener, WorkerMetrics) | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Metric names, labels and lifecycle |
| IDR-006 | `jmeter/ad-auth.jmx` | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Thread groups, sampler order, CSV columns, listener wiring |
| IDR-007 | `samplers/pom.xml`, `pom.xml`, `Makefile`, `docker/jmeter/Dockerfile` | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Build, dependencies and packaging |
| IDR-008 | `README.md` (repository root) | Documentation | pc-dae/AD-loadtest | 01 December 2026 | Public | Project context, profiles and terminology |
| IDR-009 | `docker-compose.yml`, `docker/prometheus/prometheus.yml`, `charts/ad-loadtest/templates/prometheus-config.yaml`, `charts/ad-loadtest/templates/generators.yaml`, controller `RunManager.java` and `RunRequest.java` | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Where generator index, run id and scrape ports are set |
| IDR-010 | Conversation with Paul Carlton | Conversation | Paul Carlton, Claude | 01 December 2026 | Internal | Request for documentation and comments |
