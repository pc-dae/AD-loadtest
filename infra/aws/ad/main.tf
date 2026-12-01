# Windows Server domain controllers for a new AD forest, in the EKS cluster's private subnets so the
# load generators reach them directly and nothing is exposed to the internet. DC1 creates the forest,
# installs an enterprise CA (so the DCs get LDAPS certificates) and seeds the load-test users; DC2, if
# any, joins as a replica. See the PowerShell templates for the steps, they run on every boot and
# carry on after each reboot.
#
# The passwords are generated here and passed in the user data, readable by anyone who can describe
# the instances: fine for a disposable lab, not for anything real. The tf-runner role can't create
# Parameter Store or Secrets Manager entries, and the DCs' instance profile only grants Systems
# Manager access (see aws_iam_role.dc below).

# Zones the account can use without opting in. Their order picks each DC's subnet, see aws_subnet.dc.
data "aws_availability_zones" "available" {
  state = "available"
  filter {
    name   = "opt-in-status"
    values = ["opt-in-not-required"]
  }
}

# The EKS module tags its VPC with the cluster name. The DCs share it so the load generators reach them
# without peering or public addresses.
data "aws_vpc" "eks" {
  filter {
    name   = "tag:Name"
    values = [var.eks_cluster_name]
  }
}

# The EKS module's private subnets (tagged for internal load balancers), one per availability zone, in the
# same zone order as the cluster's. DC1 goes in the first zone and DC2 in the second, so losing one zone
# leaves a DC running.
data "aws_subnet" "dc" {
  count             = var.dc_count
  vpc_id            = data.aws_vpc.eks.id
  availability_zone = data.aws_availability_zones.available.names[count.index]
  filter {
    name   = "tag:kubernetes.io/role/internal-elb"
    values = ["1"]
  }
}

# The latest Amazon-published Windows Server AMI matching the name filter. A newer release doesn't replace
# running DCs, see ignore_changes on aws_instance.dc.
data "aws_ami" "windows" {
  most_recent = true
  owners      = ["amazon"]
  filter {
    name   = "name"
    values = [var.windows_ami_name]
  }
}

locals {
  # Fixed IPs, so the chart's DC list, DC2's DNS server and the outputs are known before the instances boot
  # and survive a stop and start. Host number dc_ip_offset puts them high in each subnet, away from the
  # addresses EKS hands out from the bottom (see variables.tf).
  dc_ips = [for s in data.aws_subnet.dc : cidrhost(s.cidr_block, var.dc_ip_offset)]
  # Rendered once and inlined into both DC scripts.
  telegraf_setup = templatefile("${path.module}/telegraf.ps1.tftpl", {
    telegraf_version = var.telegraf_version
    telegraf_sha256  = var.telegraf_sha256
    metrics_port     = var.metrics_port
  })
}

# Restricted to characters that are safe in PowerShell single-quoted strings, CSV and properties files.
# The minimums satisfy Windows' default complexity rules, which apply to the local Administrator before
# DC1 relaxes the domain policy. Also used as the Directory Services Restore Mode password.
resource "random_password" "admin" {
  length           = 20
  override_special = "!#-_=+"
  min_upper        = 2
  min_lower        = 2
  min_numeric      = 2
  min_special      = 2
}

# Shared by every load-test user, svc-ltapp and the LTPCnnnnn$ computer accounts, so the chart only needs
# one password. Changing it after seeding doesn't update existing accounts.
resource "random_password" "test_user" {
  length           = 16
  override_special = "!#-_=+"
  min_upper        = 1
  min_lower        = 1
  min_numeric      = 1
  min_special      = 1
}

# All protocols from the VPC CIDR only: AD needs many ports (DNS, Kerberos, LDAP/LDAPS, SMB, RPC and its
# dynamic range, replication, Telegraf's metrics port), and pods, nodes and the other DC are all in the VPC.
# Nothing outside the VPC can reach the DCs; administration is through Systems Manager instead.
resource "aws_security_group" "dc" {
  name        = "${var.eks_cluster_name}-ad-dc"
  description = "AD domain controllers: everything from inside the VPC only"
  vpc_id      = data.aws_vpc.eks.id

  ingress {
    description = "AD, DNS, Kerberos, LDAP(S), SMB and replication from the VPC"
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = [data.aws_vpc.eks.cidr_block]
  }

  # Unrestricted outbound, through the EKS VPC's NAT gateway: Windows activation and updates, the Telegraf
  # download and the Systems Manager endpoints.
  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }

  tags = {
    Name = "${var.eks_cluster_name}-ad-dc"
  }
}

# Systems Manager access, so the DCs can be reached without public access: Session Manager shells, e.g. to read
# C:\ad-loadtest-setup.log, and port forwarding for RDP, see bin/aws-dc.sh. The name must be <cluster>-ec2-*, the
# tofu-controller runner's role can only create those, see mac-k8s terraform/aws/eks/tf-runner.tf
resource "aws_iam_role" "dc" {
  name = "${var.eks_cluster_name}-ec2-ad-dc"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "ec2.amazonaws.com" }
      Action    = "sts:AssumeRole"
    }]
  })
}

# The AWS managed policy the SSM agent needs to register and accept sessions and Run Command, nothing else.
resource "aws_iam_role_policy_attachment" "dc_ssm" {
  role       = aws_iam_role.dc.name
  policy_arn = "arn:aws:iam::aws:policy/AmazonSSMManagedInstanceCore"
}

resource "aws_iam_instance_profile" "dc" {
  name = "${var.eks_cluster_name}-ec2-ad-dc"
  role = aws_iam_role.dc.name
}

# DC1 (index 0) runs dc1.ps1.tftpl and creates the forest; any further DC runs dc-replica.ps1.tftpl.
resource "aws_instance" "dc" {
  count                  = var.dc_count
  ami                    = data.aws_ami.windows.id
  instance_type          = var.instance_type
  subnet_id              = data.aws_subnet.dc[count.index].id
  private_ip             = local.dc_ips[count.index]
  vpc_security_group_ids = [aws_security_group.dc.id]
  # Added to existing DCs in place, it doesn't replace them
  iam_instance_profile = aws_iam_instance_profile.dc.name

  user_data = templatefile(count.index == 0 ? "${path.module}/dc1.ps1.tftpl" : "${path.module}/dc-replica.ps1.tftpl", {
    computer_name      = "DC${count.index + 1}"
    domain_name        = var.domain_name
    netbios_name       = var.netbios_name
    admin_password     = random_password.admin.result
    test_user_password = random_password.test_user.result
    user_count         = var.user_count
    role_groups        = var.role_groups
    nest_depth         = var.nest_depth
    computer_count     = var.computer_count
    dc1_ip             = local.dc_ips[0]
    telegraf_setup     = local.telegraf_setup
  })

  # 50 GiB rather than the AMI's 30 GiB, leaving room for AD, the CA, logs and Windows updates.
  root_block_device {
    volume_type = "gp3"
    volume_size = 50
    encrypted   = true
  }

  # IMDSv2 only.
  metadata_options {
    http_tokens = "required"
  }

  tags = {
    Name = "${var.eks_cluster_name}-ad-dc${count.index + 1}"
  }

  lifecycle {
    # A new AMI release or script change must never replace a domain controller, that would
    # destroy the domain. Recreate the DCs deliberately instead, e.g. with -replace.
    ignore_changes = [ami, user_data]
  }
}
