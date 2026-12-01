CONFIDENTIALITY: PUBLIC
STATUS: DRAFT - UNREVIEWED

# Scripts

Helper scripts for the AWS phase of AD-loadtest. The AWS account is a 6-day, $75 sandbox lease, so these scripts help you see what's running, reach the domain controllers, and tear them down. The cluster itself is created and destroyed from the config repository [pc-dae-gitops/aws-ad-loadtest](https://github.com/pc-dae-gitops/aws-ad-loadtest); see [`infra/aws/README.md`](../infra/aws/README.md) for the infrastructure.

| Script | Purpose | Talks to |
|---|---|---|
| [`aws-status.sh`](aws-status.sh) | Lists what is running in the account and roughly what it costs | AWS (read-only) |
| [`aws-dc.sh`](aws-dc.sh) | Reaches a domain controller through Systems Manager: set-up log, PowerShell session or RDP | AWS (EC2, Systems Manager) |
| [`aws-teardown.sh`](aws-teardown.sh) | Destroys the domain controllers before the EKS cluster is torn down | EKS cluster (kubectl, flux) |

## Prerequisites

| Tool | Needed by | Notes |
|---|---|---|
| AWS CLI v2 | `aws-status.sh`, `aws-dc.sh` | Uses the current credentials, e.g. `AWS_PROFILE=sandbox` after `aws sso login --profile sandbox` |
| Session Manager plugin | `aws-dc.sh shell`, `aws-dc.sh rdp` | `brew install --cask session-manager-plugin`. `aws-dc.sh log` doesn't need it |
| kubectl | `aws-teardown.sh` | Current context must be the EKS cluster, e.g. `KUBECONFIG=~/.kube/eks-ad-loadtest.yaml` |
| flux CLI | `aws-teardown.sh` | Suspends the `ad-loadtest-infra` Kustomization |

| Environment variable | Used by | Default |
|---|---|---|
| `AWS_REGION` | `aws-status.sh`, `aws-dc.sh` | The AWS CLI's configured region |
| `EKS_CLUSTER_NAME` | `aws-dc.sh` | `ad-loadtest` |

## aws-status.sh

Shows the account and region, running or pending EC2 instances (name, type, platform, private IP, launch time), EKS clusters, available NAT gateways and load balancers, then a note of approximate eu-west-1 hourly prices. It lists everything in the region, not only AD-loadtest's resources, so anything left running shows up. It changes nothing.

```bash
bin/aws-status.sh
AWS_REGION=eu-west-1 bin/aws-status.sh
```

Run it at the end of every session, after teardown, to confirm nothing is still costing money. The prices are fixed in the script, not looked up.

## aws-dc.sh

```
aws-dc.sh log [dc number] [lines]
aws-dc.sh shell [dc number]
aws-dc.sh rdp [dc number]
```

The domain controllers have no public address, so this script uses Systems Manager. It finds the running instance tagged `<EKS_CLUSTER_NAME>-ad-dc<N>` (default DC 1) and checks its SSM agent is online before doing anything.

| Action | What it does |
|---|---|
| `log` | Runs `Get-Content C:\ad-loadtest-setup.log -Tail <lines>` (default 50) on the DC with Run Command and prints the output. Shows how far the boot-time set-up has got |
| `shell` | Starts a Session Manager session, a PowerShell prompt on the DC |
| `rdp` | Forwards `localhost:<13388 + N>` (DC1 13389, DC2 13390) to the DC's RDP port, and prints how to get the password |

Examples:

```bash
bin/aws-dc.sh log            # last 50 lines of DC1's set-up log
bin/aws-dc.sh log 2 200      # last 200 lines of DC2's
bin/aws-dc.sh shell 1        # PowerShell on DC1
bin/aws-dc.sh rdp 2          # then RDP to localhost:13390 as LAB\Administrator
```

The RDP password is the `adminPassword` output:

```bash
kubectl --kubeconfig ~/.kube/eks-ad-loadtest.yaml get secret ad-loadtest-ad-outputs -n flux-system \
  -o jsonpath='{.data.adminPassword}' | base64 -d
```

If it reports that the DC isn't registered with Systems Manager, wait a few minutes (the agent registers shortly after the instance gets its instance profile) or reboot the instance. An unknown or missing action prints the usage, but only after the instance lookup, so it needs AWS credentials and a running DC.

## aws-teardown.sh

```
aws-teardown.sh [--yes] [--debug]
```

Destroys the domain controllers and everything else `infra/aws/ad` created. Run it **before** `eks-teardown.sh`: the DCs are in the EKS VPC, which can't be deleted while they exist.

| Option | Meaning |
|---|---|
| `--yes` | Don't ask for confirmation |
| `--debug` | Trace the script (`set -x`) |
| `--help` | Print usage |

Steps:

1. Refuses to run unless kubectl's current context is an EKS cluster (server ending `.eks.amazonaws.com`), so it can't act on the kind cluster by mistake.
2. Asks for confirmation unless `--yes`.
3. Suspends the `ad-loadtest-infra` Kustomization, so Flux doesn't recreate what it deletes.
4. Deletes the `ad-loadtest-secrets` ResourceSet, which also removes the copied `ad-loadtest-ad` Secret.
5. Deletes the `ad-loadtest-ad` `Terraform` object. It has `destroyResourcesOnDeletion: true`, so tofu-controller destroys the AWS resources before the object goes.
6. Waits up to 30 minutes for the object to disappear, and exits with an error if it's still there.

Typical teardown, from the config repository:

```bash
cd target-cluster && ../../../pc-dae/AD-loadtest/bin/aws-teardown.sh   # destroy the domain controllers
cd .. && eks-teardown.sh                                                # destroy EKS, VPC, NAT
../../pc-dae/AD-loadtest/bin/aws-status.sh                              # confirm nothing is left
```

To create the domain controllers again on the same cluster:

```bash
flux resume kustomization ad-loadtest-infra -n flux-system
```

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
| IDR-001 | bin/aws-dc.sh, aws-status.sh, aws-teardown.sh | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Purpose, usage, options and steps of each script |
| IDR-002 | infra/aws/flux/ad.yaml, secrets.yaml | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Objects the teardown deletes; outputs Secret |
| IDR-003 | infra/aws/ad/main.tf | Code File | pc-dae/AD-loadtest | 01 December 2026 | Public | Instance names and Systems Manager access |
| IDR-004 | README.md (AWS section) | Documentation | pc-dae/AD-loadtest | 01 December 2026 | Public | Context and costs |
| IDR-005 | README.md (AWS target cluster section) | Documentation | pc-dae-gitops/aws-ad-loadtest | 01 December 2026 | Public | Teardown order and commands |
| IDR-006 | Conversation with Paul Carlton | Conversation | Paul Carlton, Claude | 01 December 2026 | Internal | Request for documentation and comments |
