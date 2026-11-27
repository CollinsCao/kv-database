locals {
  database_nodes = var.enable_compute ? toset(["n1", "n2", "n3", "n4", "n5"]) : toset([])
}
data "aws_ssm_parameter" "ami" {
  count = var.enable_compute && var.ami_id == null ? 1 : 0
  name  = "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-x86_64"
}
resource "aws_instance" "database" {
  for_each                    = local.database_nodes
  ami                         = var.ami_id != null ? var.ami_id : nonsensitive(data.aws_ssm_parameter.ami[0].value)
  instance_type               = var.database_instance_type
  subnet_id                   = aws_subnet.public[(tonumber(substr(each.key, 1, 1)) - 1) % 2].id
  vpc_security_group_ids      = [aws_security_group.database.id]
  iam_instance_profile        = var.instance_profile_name
  associate_public_ip_address = true
  user_data                   = file("${path.module}/bootstrap.sh")
  user_data_replace_on_change = true
  metadata_options {
    http_endpoint = "enabled"
    http_tokens   = "required"
  }
  root_block_device {
    volume_size           = 12
    volume_type           = "gp3"
    encrypted             = true
    delete_on_termination = true
  }
  dynamic "credit_specification" {
    for_each = startswith(var.database_instance_type, "t3") ? [1] : []
    content { cpu_credits = "standard" }
  }
  tags       = { Name = "${local.name}-${each.key}", Component = "database", Node = each.key }
  depends_on = [aws_route_table_association.public]
}
resource "aws_instance" "client" {
  count                       = var.enable_compute ? 1 : 0
  ami                         = var.ami_id != null ? var.ami_id : nonsensitive(data.aws_ssm_parameter.ami[0].value)
  instance_type               = var.client_instance_type
  subnet_id                   = aws_subnet.public[1].id
  vpc_security_group_ids      = [aws_security_group.client.id]
  iam_instance_profile        = var.instance_profile_name
  associate_public_ip_address = true
  user_data                   = file("${path.module}/bootstrap.sh")
  user_data_replace_on_change = true
  metadata_options {
    http_endpoint = "enabled"
    http_tokens   = "required"
  }
  root_block_device {
    volume_size           = 12
    volume_type           = "gp3"
    encrypted             = true
    delete_on_termination = true
  }
  dynamic "credit_specification" {
    for_each = startswith(var.client_instance_type, "t3") ? [1] : []
    content { cpu_credits = "standard" }
  }
  tags       = { Name = "${local.name}-client", Component = "load-client" }
  depends_on = [aws_route_table_association.public]
}
