#!/usr/bin/env bash
# Reaches the AWS domain controllers through Systems Manager, they have no public access. Uses the AWS CLI's
# current credentials, e.g. AWS_PROFILE. shell and rdp need the Session Manager plugin,
# brew install --cask session-manager-plugin
#   aws-dc.sh log [dc number] [lines]  the end of the DC's set-up log, C:\ad-loadtest-setup.log, default DC 1, 50 lines
#   aws-dc.sh shell [dc number]        a PowerShell session on the DC
#   aws-dc.sh rdp [dc number]          forwards localhost:<13388 + dc number> to the DC's RDP port, log on as
#                                      <NetBIOS name>\Administrator with the adminPassword in the EKS cluster's
#                                      ad-loadtest-ad-outputs secret, see below
# EKS_CLUSTER_NAME (default ad-loadtest) and AWS_REGION select the DCs.
set -euo pipefail

action="${1:-}"
dc="${2:-1}"
region="${AWS_REGION:-$(aws configure get region)}"
cluster="${EKS_CLUSTER_NAME:-ad-loadtest}"

instance="$(aws ec2 describe-instances --region "${region}" \
    --filters "Name=tag:Name,Values=${cluster}-ad-dc${dc}" Name=instance-state-name,Values=running \
    --query 'Reservations[0].Instances[0].InstanceId' --output text)"
if [ -z "${instance}" ] || [ "${instance}" == "None" ]; then
    echo "No running instance named ${cluster}-ad-dc${dc} in ${region}" >&2
    exit 1
fi
if [ "$(aws ssm describe-instance-information --region "${region}" --filters "Key=InstanceIds,Values=${instance}" \
        --query 'InstanceInformationList[0].PingStatus' --output text)" != "Online" ]; then
    echo "${cluster}-ad-dc${dc}, ${instance}, isn't registered with Systems Manager yet, its SSM agent registers" >&2
    echo "within a few minutes of it getting its instance profile, or try again after rebooting it" >&2
    exit 1
fi

case "${action}" in
    log)
        lines="${3:-50}"
        command_id="$(aws ssm send-command --region "${region}" --instance-ids "${instance}" \
            --document-name AWS-RunPowerShellScript \
            --parameters "commands=[\"Get-Content C:\\\\ad-loadtest-setup.log -Tail ${lines}\"]" \
            --query Command.CommandId --output text)"
        aws ssm wait command-executed --region "${region}" --command-id "${command_id}" --instance-id "${instance}" || true
        aws ssm get-command-invocation --region "${region}" --command-id "${command_id}" --instance-id "${instance}" \
            --query '[StandardOutputContent, StandardErrorContent]' --output text
        ;;
    shell)
        aws ssm start-session --region "${region}" --target "${instance}"
        ;;
    rdp)
        port=$((13388 + dc))
        echo "Connect your RDP client to localhost:${port}, user <NetBIOS name>\\Administrator, e.g. LAB\\Administrator"
        echo "Password: kubectl --kubeconfig ~/.kube/eks-${cluster}.yaml get secret ad-loadtest-ad-outputs -n flux-system \\"
        echo "  -o jsonpath='{.data.adminPassword}' | base64 -d"
        aws ssm start-session --region "${region}" --target "${instance}" \
            --document-name AWS-StartPortForwardingSession \
            --parameters "portNumber=3389,localPortNumber=${port}"
        ;;
    *)
        sed -n '2,10p' "$0" | sed 's/^# \{0,1\}//' >&2
        exit 1
        ;;
esac
