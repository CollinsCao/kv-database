terraform {
  required_version = ">= 1.7, < 2.0"
  backend "local" {}
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.20"
    }
  }
}

provider "aws" {
  region              = var.aws_region
  profile             = var.aws_profile
  allowed_account_ids = [var.aws_account_id]
  default_tags {
    tags = {
      Project     = "cs6650-assignment4"
      Environment = var.environment
      ManagedBy   = "Terraform"
    }
  }
}
