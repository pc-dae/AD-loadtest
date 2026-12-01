CONFIDENTIALITY: PUBLIC
STATUS: DRAFT - UNREVIEWED

# AWS infrastructure

This folder builds the Windows Server Active Directory that the load tester runs against in AWS: one or two domain controllers in a new `lab.local` forest, inside the EKS cluster's VPC. It holds two things:

| Path | What it is |
|---|---|
| [`flux/`](flux) | The Kubernetes objects applied on the EKS cluster: a tofu-controller `Terraform` object and a Flux Operator `ResourceSet` that copies its outputs to the app |
| [`ad/`](ad) | The Terraform module the `Terraform` object applies, and the PowerShell user-data templates the domain controllers run at boot |

The AWS account is a sandbox lease limited to 6 days and $75, so everything here is meant to be created, used and destroyed, as often as needed. The cluster lifecycle (up, use, tear down) is documented in the config repository [pc-dae-gitops/aws-ad-loadtest](https://github.com/pc-dae-gitops/aws-ad-loadtest).

![AWS deployment](../../docs/images/aws.png)

## What gets created, in which order, by whom

| Step | Who | What |
|---|---|---|
| 1 | You, `setup.sh --kind --target eks` in the config repository | A local kind cluster with Flux and tofu-controller |
| 2 | `setup.sh` and tofu-controller on kind (mac-k8s Terraform) | The S3 state bucket and DynamoDB lock table, then EKS: VPC, private subnets, NAT gateway, two t3.large nodes, and the `tf-runner` IAM role |
| 3 | Flux on EKS | Bootstraps from the config repository's `target-cluster` folder, including core-eks (tofu-controller) and the `tf-config` ConfigMap (region, state bucket, lock table, cluster name, owner) |
| 4 | Flux on EKS, `ad-loadtest-infra` Kustomization | Applies this repository's `infra/aws/flux` from the `main` branch, substituting the `tf-config` settings and the `ad_*` overrides |
| 5 | tofu-controller on EKS, `Terraform` object `ad-loadtest-ad` | Plans and applies `infra/aws/ad` with the `tf-runner` role: passwords, security group, IAM role and instance profile, and the domain controller instances |
| 6 | The domain controllers themselves | Run their user-data scripts across several reboots: forest, CA, test data, Telegraf, replica (see below). Allow about 30 to 45 minutes |
| 7 | tofu-controller, then the `ad-loadtest-secrets` ResourceSet | Writes the outputs to the `ad-loadtest-ad-outputs` Secret in `flux-system`, which is copied to `ad-loadtest-ad` in the `ad-loadtest` namespace |
| 8 | The apps ResourceSet | Deploys the `ad-loadtest` chart, which reads the passwords and DC list from `ad-loadtest-ad` |

Note that tofu-controller applies whatever is on `main`: changes on a branch have no effect on AWS until merged.

## Files

| File | Purpose |
|---|---|
| `flux/kustomization.yaml` | Lists the two objects below; deployed by the `ad-loadtest-infra` Kustomization |
| `flux/ad.yaml` | `Terraform` object: source path, S3 backend, variables, `approvePlan: auto`, `destroyResourcesOnDeletion: true`, outputs Secret |
| `flux/secrets.yaml` | `ResourceSet` that copies the outputs Secret into the app's namespace once both exist |
| `ad/versions.tf` | Terraform and provider versions, AWS provider with default tags (`Application`, `Cluster`, `ManagedBy`, `email`) |
| `ad/variables.tf` | Inputs, see [Variables](#variables) |
| `ad/main.tf` | Data sources (VPC, subnets, AMI), passwords, security group, SSM role, instances |
| `ad/outputs.tf` | Outputs written to the Secret |
| `ad/dc1.ps1.tftpl` | DC1 user data: rename, forest, Telegraf, CA, password policy, users, groups and computers |
| `ad/dc-replica.ps1.tftpl` | DC2 user data: rename, wait for DC1, promote as a replica, Telegraf |
| `ad/telegraf.ps1.tftpl` | Telegraf install and configuration, inlined into both DC scripts |

## The Flux objects

### `Terraform` object `ad-loadtest-ad`

| Setting | Value | Why |
|---|---|---|
| `path`, `sourceRef` | `./infra/aws/ad` from the `ad-loadtest` GitRepository | The GitRepository is defined in the config repository and tracks `main` |
| `interval`, `retryInterval` | 30m, 2m | Periodic re-plan to correct drift; quick retry after a failure |
| `approvePlan` | `auto` | No manual approval, the lab is created and destroyed unattended. `ignore_changes` stops re-plans replacing the DCs |
| `storeReadablePlan` | `human` | The plan is readable in the `tfplan-default-ad-loadtest-ad` ConfigMap |
| `destroyResourcesOnDeletion` | `true` | Deleting the object destroys the DCs; this is how `bin/aws-teardown.sh` works |
| `backendConfig` | S3, key `ad-loadtest/ad/terraform.tfstate`, DynamoDB locking, encrypted | Same bucket and lock table as the EKS cluster's own state, from `tf-config` |
| `varsFrom` | `tf-config` keys `region`, `owner_email`, `eks_cluster_name` | Cluster-specific settings, no defaults in the module |
| `vars` | `dc_count`, `instance_type`, `user_count`, `role_groups`, `nest_depth`, `computer_count` | Each from an `ad_*` postBuild substitution, with a default if unset |
| `writeOutputsToSecret` | `ad-loadtest-ad-outputs` in `flux-system` | Passwords and IPs for the chart and for people |

### Outputs and the Secrets

| Output | Sensitive | Used by |
|---|---|---|
| `adminPassword` | Yes | The chart (`secrets.existingSecret: ad-loadtest-ad`); RDP and shell log-on as `LAB\Administrator` |
| `testUserPassword` | Yes | The chart; password of every `ltuserNNNNN`, `svc-ltapp` and `LTPCNNNNN$` account |
| `dc1_ip` | No | Reference: first DC's private IP |
| `dc_ips` | No | The chart (`dc.hostsSecretKey: dc_ips`): comma-separated list the load generators and Prometheus use |
| `instance_ids` | No | Reference: comma-separated EC2 instance IDs |

tofu-controller writes all five to `flux-system/ad-loadtest-ad-outputs`. The `ad-loadtest-secrets` ResourceSet waits for that Secret and the `ad-loadtest` namespace, then creates `ad-loadtest/ad-loadtest-ad` with the annotation `fluxcd.controlplane.io/copyFrom`, so it holds the same keys. It re-checks every 5 minutes.

## Domain controller boot sequence

Each instance's user data is a PowerShell script with `<persist>true</persist>`, so EC2Launch runs it at **every** boot. The scripts don't count steps: each run looks at the machine's state (computer name, domain role, a marker file) and carries on from there. Every restart is `shutdown.exe /r /t 30`, a 30-second delay, so EC2Launch can record that the user data finished before Windows restarts; an immediate restart can stop EC2Launch first, and then it skips the user data at the next boot. All output is appended to `C:\ad-loadtest-setup.log`.

### DC1 (`dc1.ps1.tftpl`)

| Boot | Condition | What happens |
|---|---|---|
| 1 | Name isn't `DC1` | Sets the local Administrator password (it becomes the domain Administrator), renames to `DC1`, restarts |
| 2 | Not a domain controller (DomainRole below 4) | Installs AD DS and creates the forest (`lab.local`, NetBIOS `LAB`, DNS, DSRM password = admin password), restarts |
| 3 | A domain controller, no marker | Installs Telegraf, waits for AD Web Services, then seeds (below) and writes `C:\ad-loadtest-seeded.txt` |
| 4+ | Marker present | Makes sure Telegraf is installed and running, then exits |

Seeding, in order. Every step checks before it creates, so a run that stopped part-way can run again:

1. **Certificate Services.** Installs an enterprise root CA named `LAB-CA`, unless its registry configuration already exists, then runs `certutil -pulse`. Domain controllers auto-enrol for a Domain Controller certificate, which gives LDAPS on port 636 a certificate. The CA is installed only after promotion, because promotion fails if Certificate Services is already installed.
2. **Lab password policy.** No lockout, no maximum or minimum age, no history, no complexity. The load tests reuse the same accounts and send wrong passwords on purpose.
3. **Groups**, all global in `CN=Users`: `LT-Authorised`, `LT-Authorised-Nested` (a member of `LT-Authorised`), `LT-Denied`, the chain `LT-Nest-01` to `LT-Nest-NN` (each a member of the next, the last a member of `LT-Authorised`), and `LT-Role-001` to `LT-Role-NNN`.
4. **Users**: `svc-ltapp` (the account the load tester binds as for authorisation searches) and `ltuser00001` to `ltuserNNNNN`, all with the test user password and `PasswordNeverExpires`. Membership uses the same scheme as the Samba lab (`docker/samba-dc/seed-users.py`) and the chart's users CSV:

   | User number `i` | Membership or state |
   |---|---|
   | `i % 4 == 0` | `LT-Authorised` |
   | `i % 8 == 1` | `LT-Authorised-Nested` |
   | `i % 8 == 5` | `LT-Nest-01` (authorised through the nesting chain) |
   | otherwise | `LT-Denied` |
   | `i % 10 == 0` | Also in every `LT-Role-NNN` group ("heavy" users with large Kerberos tickets) |
   | `i % 50 == 3` | Disabled |
   | `i % 50 == 7` | Expired (account expiry 2020-01-01) |

5. **Computer accounts**: `LTPC00001$` to `LTPC00100$` by default (`computer_count`) in `CN=Computers`, enabled, with the test user password, for computer-account Kerberos logons.
6. **Marker**: writes `C:\ad-loadtest-seeded.txt` with the counts and a timestamp. Only then is the domain set-up complete.

### DC2 (`dc-replica.ps1.tftpl`)

| Boot | Condition | What happens |
|---|---|---|
| 1 | Name isn't `DC2` | Sets the local Administrator password, renames to `DC2`, restarts |
| 2 | Not a domain controller | Points DNS at DC1, waits up to an hour for DC1's DNS to resolve `lab.local` and for AD Web Services (port 9389), promotes itself as an additional DC with DNS, restarts |
| 3+ | A domain controller | Makes sure Telegraf is installed and running, runs `certutil -pulse` for its LDAPS certificate, exits |

Users, groups and the CA's configuration replicate from DC1; DC2 doesn't seed anything.

### Telegraf (`telegraf.ps1.tftpl`)

Both DCs, once promoted, install Telegraf as a Windows service that serves performance counters in Prometheus format on port 9273. The chart's Prometheus scrapes it (`dcMetrics.enabled`), and the controller stores each run's averages for comparisons.

- The release is pinned (`telegraf_version`) and the download is checked against `telegraf_sha256`.
- Counters: processor, memory, the `lsass` process, NTDS (LDAP binds, searches, sessions, ATQ threads and latency), Kerberos and NTLM authentications, and Netlogon semaphores. Collected every 5 seconds.
- A Windows Firewall rule opens the port; the security group still limits it to the VPC.
- The installed service marks completion. A failure is logged and retried at the next boot; it never stops the DC set-up.

## Networking and security

| Aspect | Choice | Why |
|---|---|---|
| Placement | EKS VPC, private subnets tagged `kubernetes.io/role/internal-elb`, one per availability zone (DC1 in the first zone, DC2 in the second) | Load generators reach the DCs directly, no peering; no public addresses |
| Fixed IPs | Host number `dc_ip_offset` (4000) in each subnet, e.g. `10.0.15.160` in a /20 | Known before boot, so the outputs, the chart and DC2's DNS setting don't depend on DHCP. High in the subnet because EKS nodes, pods and control-plane interfaces take addresses from the bottom |
| Security group | All protocols inbound from the VPC CIDR only, all outbound | AD needs many ports (DNS, Kerberos, LDAP/LDAPS, SMB, RPC dynamic range, replication, metrics), and every client is in the VPC. Outbound goes through the NAT gateway |
| Administration | IAM role and instance profile `<cluster>-ec2-ad-dc` with `AmazonSSMManagedInstanceCore` | Session Manager shells, Run Command and RDP port forwarding without opening any port. The name must start `<cluster>-ec2-`, the only roles the `tf-runner` role may create |
| Instance metadata | IMDSv2 required | Standard hardening |
| Disk | 50 GiB gp3, encrypted | Room for AD, the CA, logs and updates |
| Passwords | `random_password`, passed in the user data and the outputs | The `tf-runner` role can't use Parameter Store or Secrets Manager. Anyone who can read the instance user data can read them: fine for a disposable lab, not for anything real. The character set (`!#-_=+`) is safe in PowerShell single-quoted strings, CSV and properties files |
| Replacement | `ignore_changes = [ami, user_data]` | A new AMI release or a script change must never replace a DC, that would destroy the domain. Recreate deliberately instead (see below) |

## Variables

`region`, `owner_email` and `eks_cluster_name` are required and come from the `tf-config` ConfigMap. The others have defaults; those with a Flux override are set in the config repository's `target-cluster/flux/ad-loadtest-infra.yaml` `postBuild.substitute`.

| Variable | Default | Flux override | Meaning |
|---|---|---|---|
| `region` | none | `tf-config` | AWS region |
| `owner_email` | none | `tf-config` | `email` tag on every resource |
| `eks_cluster_name` | none | `tf-config` | EKS cluster whose VPC hosts the DCs; also the prefix of resource names |
| `domain_name` | `lab.local` | | AD DNS domain; must match the chart's `domain` values |
| `netbios_name` | `LAB` | | AD NetBIOS name; also names the CA `LAB-CA` |
| `dc_count` | `2` | `ad_dc_count` | 1 or 2 DCs, each in its own zone. 1 saves about $0.06/h |
| `instance_type` | `t3.medium` | `ad_instance_type` | DC instance type |
| `user_count` | `500` | `ad_user_count` | `ltuser00001` to `ltuserNNNNN`; must match the chart's `users.count` |
| `role_groups` | `200` | `ad_role_groups` | `LT-Role-NNN` groups each heavy user is in; must match `users.roleGroups` |
| `nest_depth` | `8` | `ad_nest_depth` | Length of the `LT-Nest-NN` chain, at least 1; must match `users.nestDepth` |
| `computer_count` | `100` | `ad_computer_count` | `LTPCNNNNN$` computer accounts for machine logons |
| `telegraf_version` | `1.40.3` | | Telegraf release on each DC |
| `telegraf_sha256` | SHA-256 of the 1.40.3 Windows zip | | Must be updated with `telegraf_version` |
| `metrics_port` | `9273` | | Telegraf's Prometheus port; must match the chart's `dcMetrics.port` |
| `dc_ip_offset` | `4000` | | Host number of each DC's fixed IP in its subnet |
| `windows_ami_name` | `Windows_Server-2022-English-Full-Base-*` | | Name filter for the latest Amazon Windows AMI |

The test data counts are applied only when DC1 seeds, once. Changing them later has no effect on an existing domain (the marker file and `ignore_changes` on `user_data`): recreate the DCs.

## Cost guard rails and teardown

Running everything costs about $0.45 an hour; the DCs are about $0.12 of that. See the top-level README for the breakdown.

- Use AWS in sessions and tear down in between. `bin/aws-status.sh` lists running instances, EKS clusters, NAT gateways and load balancers in the account.
- Tear down in this order, because the DCs are in the EKS VPC, which can't be deleted while they exist:
  1. `bin/aws-teardown.sh` with kubectl on the EKS cluster. It suspends `ad-loadtest-infra` (so Flux doesn't recreate anything), deletes the `ad-loadtest-secrets` ResourceSet and the `Terraform` object, and waits up to 30 minutes for tofu-controller's destroy.
  2. `eks-teardown.sh` from the config repository.
  3. `bin/aws-status.sh` to confirm nothing is left.
- To recreate only the DCs, run `bin/aws-teardown.sh`, then `flux resume kustomization ad-loadtest-infra -n flux-system`.

See [`bin/README.md`](../../bin/README.md) for the scripts.

## Troubleshooting

| Symptom or question | What to do |
|---|---|
| What is a DC doing? | `bin/aws-dc.sh log 1` (or `2`) prints the end of `C:\ad-loadtest-setup.log` through Run Command; add a line count, e.g. `bin/aws-dc.sh log 1 200` |
| Need a shell | `bin/aws-dc.sh shell 1` opens a Session Manager PowerShell session. Needs the Session Manager plugin |
| Need the desktop | `bin/aws-dc.sh rdp 1` forwards `localhost:13389` (DC2: `13390`) to RDP. Log on as `LAB\Administrator` with `adminPassword` from the outputs Secret |
| "isn't registered with Systems Manager yet" | The SSM agent registers a few minutes after the instance gets its profile. Wait, or reboot the instance |
| Has DC1 finished? | `C:\ad-loadtest-seeded.txt` exists and the log ends with `Domain lab.local ready with 500 load-test users` |
| Set-up stopped part-way | Any error stops the script (`ErrorActionPreference = 'Stop'`) and nothing restarts the instance. Read the log, then reboot the instance; the next run carries on from where it stopped |
| DC2 never promoted | It waits up to an hour for DC1. Check DC1's log first, then reboot DC2 once DC1 is ready |
| No LDAPS certificate | Run `certutil -pulse` on the DC, and check the CA is installed on DC1 (`certutil -ping`) |
| No DC metrics in Grafana | Check the `telegraf` service on the DC and the log for `Telegraf set-up failed`; a reboot retries the install |
| Terraform state or errors | `kubectl describe terraform ad-loadtest-ad -n flux-system`; the plan is in the `tfplan-default-ad-loadtest-ad` ConfigMap |
| App waiting for its Secret | Check `ad-loadtest-ad-outputs` exists in `flux-system` and the `ad-loadtest-secrets` ResourceSet is ready |
| Recreate a DC deliberately | A new AMI or script change is ignored. Tear down and recreate (above), or force replacement with Terraform's `-replace` option |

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
| Known Limitations | Describes AD-loadtest 0.5.0; generated from the source code and may lag later changes. Not yet verified end to end on real Windows DCs. |
| Confidentiality Classification | PUBLIC |
| Version | v0.1 |

### Input Document Register

| Ref | Document Title | Document Type | Author / Source | Date | Classification | How Used |
|---|---|---|---|---|---|---|
| IDR-001 | infra/aws/ad/main.tf, variables.tf, outputs.tf, versions.tf | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Resources, variables, outputs, networking and security |
| IDR-002 | infra/aws/ad/dc1.ps1.tftpl, dc-replica.ps1.tftpl, telegraf.ps1.tftpl | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Boot sequence, seeding scheme, Telegraf |
| IDR-003 | infra/aws/flux/ad.yaml, secrets.yaml, kustomization.yaml | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Flux objects, backend, variables, outputs Secret |
| IDR-004 | bin/aws-dc.sh, aws-status.sh, aws-teardown.sh | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Teardown and troubleshooting |
| IDR-005 | README.md (AWS section) | Documentation | pc-dae/AD-loadtest | 01 December 2026 | Public | Context and costs |
| IDR-006 | charts/ad-loadtest/values.yaml and templates | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | How the chart consumes the outputs Secret |
| IDR-007 | README.md, target-cluster/flux/ad-loadtest-infra.yaml, tf-config.yaml | Code File | pc-dae-gitops/aws-ad-loadtest | 01 December 2026 | Public | Creation order, overrides, tf-config |
| IDR-008 | Conversation with Paul Carlton | Conversation | Paul Carlton, Claude | 01 December 2026 | Internal | Request for documentation and comments |
