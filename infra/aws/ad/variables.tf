# region, owner_email and eks_cluster_name have no defaults: tofu-controller supplies them from the EKS
# cluster's tf-config ConfigMap (varsFrom in ../flux/ad.yaml). The rest can be overridden through the
# ad_* postBuild substitutions of the ad-loadtest-infra Kustomization in the cluster repository.

variable "region" {
  description = "AWS region, from the tf-config ConfigMap"
  type        = string
}

variable "owner_email" {
  description = "Owner tag, from the tf-config ConfigMap"
  type        = string
}

variable "eks_cluster_name" {
  description = "EKS cluster whose VPC hosts the domain controllers, from the tf-config ConfigMap"
  type        = string
}

variable "domain_name" {
  description = "AD DNS domain name; must match the chart's domain values"
  type        = string
  default     = "lab.local"
}

variable "netbios_name" {
  description = "AD NetBIOS domain name"
  type        = string
  default     = "LAB"
}

# DC1 runs the forest set-up and DC2 the replica set-up; more than two would need more zones and subnets.
variable "dc_count" {
  description = "Domain controllers, 1 or 2. Each is in its own availability zone"
  type        = number
  default     = 2
  validation {
    condition     = var.dc_count >= 1 && var.dc_count <= 2
    error_message = "dc_count must be 1 or 2."
  }
}

variable "instance_type" {
  description = "Domain controller instance type"
  type        = string
  default     = "t3.medium"
}

variable "user_count" {
  description = "Load-test users to seed, ltuser00001..N; must match the chart's users.count"
  type        = number
  default     = 500
}

variable "role_groups" {
  description = "Extra LT-Role-nnn groups each \"heavy\" user (every 10th) is in; must match the chart's users.roleGroups"
  type        = number
  default     = 200
}

variable "nest_depth" {
  description = "Depth of the LT-Nest-nn chain the \"deep\" users authorise through; must match the chart's users.nestDepth"
  type        = number
  default     = 8
  validation {
    condition     = var.nest_depth >= 1
    error_message = "nest_depth must be at least 1."
  }
}

# Created with the test user password, so the load generators can run Kerberos logons as machines.
variable "computer_count" {
  description = "Computer accounts LTPC00001$... to create for machine-logon tests"
  type        = number
  default     = 100
}

variable "telegraf_version" {
  description = "Telegraf release installed on each DC to serve its performance counters"
  type        = string
  default     = "1.40.3"
}

# Update together with telegraf_version; the DC set-up refuses a download whose hash doesn't match.
variable "telegraf_sha256" {
  description = "SHA-256 of telegraf-<version>_windows_amd64.zip"
  type        = string
  default     = "273867D9BB070625B8FC8627F3189899B1221C2C6540DD98F6E526108A89C9C3"
}

# Must match the chart's dcMetrics.port, which its Prometheus scrapes.
variable "metrics_port" {
  description = "Port Telegraf serves DC metrics on, in Prometheus format"
  type        = number
  default     = 9273
}

variable "dc_ip_offset" {
  # High in the subnet: EKS nodes, pods (VPC CNI) and control-plane interfaces take addresses from the
  # bottom first, so a fixed low address could already be in use when the DCs are created.
  description = "Host number of each DC's fixed private IP in its subnet, e.g. 4000 gives 10.0.15.160 in the default EKS VPC's /20 subnets"
  type        = number
  default     = 4000
}

variable "windows_ami_name" {
  description = "Name filter for the Amazon Windows Server AMI"
  type        = string
  default     = "Windows_Server-2022-English-Full-Base-*"
}
