terraform {
  required_version = ">= 1.5.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 5.0"
    }
  }

  # No backend configured: this module is plan-only (terraform init -backend=false).
  # Add an S3/DynamoDB backend before any real apply.
}

provider "aws" {
  region = var.region
}
