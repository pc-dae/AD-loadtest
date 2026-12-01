# The backend is configured by the Terraform object's backendConfig, see ../flux/ad.yaml: S3 state in the
# EKS cluster's state bucket with DynamoDB locking.
terraform {
  required_version = ">= 1.10"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = ">= 6.0"
    }
    random = {
      source  = "hashicorp/random"
      version = ">= 3.6"
    }
  }
}

# Every resource is tagged with the application, cluster and owner, so it can be identified in the
# console and in cost reports.
provider "aws" {
  region = var.region
  default_tags {
    tags = {
      Application = "ad-loadtest"
      Cluster     = var.eks_cluster_name
      ManagedBy   = "tofu-controller"
      email       = var.owner_email
    }
  }
}
