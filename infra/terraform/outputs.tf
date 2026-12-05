output "database_nodes" {
  value = { for id, node in aws_instance.database : id => {
    instance_id = node.id, private_origin = "http://${node.private_ip}:8080", public_ip = node.public_ip
  } }
}
output "load_client" {
  value = var.enable_compute ? { instance_id = aws_instance.client[0].id, public_ip = aws_instance.client[0].public_ip } : null
}
output "alb_url" { value = "http://${aws_lb.main.dns_name}" }
output "repositories" { value = { for name, repo in aws_ecr_repository.application : name => repo.repository_url } }
output "ami_id" { value = var.enable_compute ? aws_instance.database["n1"].ami : null }

output "deployment" {
  description = "Non-secret metadata for the AWS deployment handoff."
  value       = { account_id = var.aws_account_id, region = var.aws_region, environment = var.environment }
}
output "target_group_arn" { value = aws_lb_target_group.database.arn }
