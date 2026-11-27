variable "aws_region" { type = string }
variable "aws_account_id" {
  type = string
  validation {
    condition     = can(regex("^[0-9]{12}$", var.aws_account_id))
    error_message = "Set the expected 12-digit AWS account ID."
  }
}
variable "aws_profile" {
  type    = string
  default = null
}
variable "environment" {
  type    = string
  default = "team"
  validation {
    condition     = can(regex("^[a-z][a-z0-9-]{0,9}$", var.environment))
    error_message = "Use 1..10 lowercase letters/digits/hyphens, starting with a letter."
  }
}
variable "vpc_cidr" {
  type    = string
  default = "10.66.0.0/16"
  validation {
    condition     = can(cidrnetmask(var.vpc_cidr)) && can(regex("/(16|17|18|19|20)$", var.vpc_cidr))
    error_message = "Use an IPv4 CIDR with prefix /16 through /20."
  }
}
variable "allowed_http_cidrs" {
  type    = set(string)
  default = ["0.0.0.0/0"]
  validation {
    condition     = length(var.allowed_http_cidrs) > 0 && alltrue([for c in var.allowed_http_cidrs : can(cidrnetmask(c))])
    error_message = "Provide valid IPv4 ALB client CIDRs."
  }
}
variable "enable_compute" {
  type        = bool
  default     = false
  description = "Create five DB hosts plus a client. False does not disable ALB costs and switching to false destroys existing hosts."
}
variable "ami_id" {
  type    = string
  default = null
  validation {
    condition     = var.ami_id == null || can(regex("^ami-([0-9a-f]{8}|[0-9a-f]{17})$", var.ami_id))
    error_message = "Use a regional AMI ID or null for initial discovery."
  }
}
variable "instance_profile_name" {
  type    = string
  default = "LabInstanceProfile"
}
variable "database_instance_type" {
  type    = string
  default = "t3.micro"
  validation {
    condition     = contains(["t3.micro", "t2.micro"], var.database_instance_type)
    error_message = "The assignment specifies t2.micro or t3.micro database hosts."
  }
}
variable "client_instance_type" {
  type    = string
  default = "t3.small"
}
variable "allow_ecr_image_deletion" {
  type    = bool
  default = false
}
