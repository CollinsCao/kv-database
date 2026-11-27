mock_provider "aws" {
  mock_data "aws_availability_zones" { defaults = { names = ["us-east-1a", "us-east-1b"] } }
  mock_data "aws_ssm_parameter" { defaults = { value = "ami-0123456789abcdef0" } }
}
variables {
  aws_region     = "us-east-1"
  aws_account_id = "000000000000"
  environment    = "mock"
  enable_compute = false
}
run "compute_opt_in" {
  command = plan
  assert {
    condition     = length(aws_instance.database) == 0 && length(aws_instance.client) == 0
    error_message = "Default must not provision compute."
  }
}
run "five_database_hosts_and_one_client" {
  command = plan
  variables { enable_compute = true }
  assert {
    condition     = length(aws_instance.database) == 5 && length(aws_instance.client) == 1 && length(aws_lb_target_group_attachment.database) == 5
    error_message = "Assignment 4 requires five database EC2 hosts, one client and five registered targets."
  }
  assert {
    condition     = aws_lb_target_group.database.load_balancing_algorithm_type == "round_robin"
    error_message = "Use balanced routing for Leaderless rather than Assignment 3 ATW."
  }
  assert {
    condition     = alltrue([for node in aws_instance.database : node.metadata_options[0].http_tokens == "required" && node.iam_instance_profile == "LabInstanceProfile"])
    error_message = "Use IMDSv2 and the existing lab profile."
  }
}
run "pinned_image_and_new_names" {
  command = plan
  variables {
    enable_compute = true
    ami_id         = "ami-0123456789abcdef0"
    environment    = "dev02"
  }
  assert {
    condition     = length(data.aws_ssm_parameter.ami) == 0 && aws_lb.main.name == "a4-dev02"
    error_message = "Do not follow a rolling image or reuse Assignment 3 names."
  }
}
run "reject_non_micro_db" {
  command = plan
  variables { database_instance_type = "t3.medium" }
  expect_failures = [var.database_instance_type]
}
