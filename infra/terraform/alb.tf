resource "aws_lb" "main" {
  name               = local.name
  internal           = false
  load_balancer_type = "application"
  security_groups    = [aws_security_group.alb.id]
  subnets            = aws_subnet.public[*].id
  depends_on         = [aws_route_table_association.public]
}
resource "aws_lb_target_group" "database" {
  name                          = "${local.name}-kv"
  port                          = 8080
  protocol                      = "HTTP"
  target_type                   = "instance"
  vpc_id                        = aws_vpc.main.id
  load_balancing_algorithm_type = "round_robin"
  deregistration_delay          = 15
  health_check {
    path                = "/health"
    matcher             = "200"
    interval            = 15
    timeout             = 5
    healthy_threshold   = 2
    unhealthy_threshold = 3
  }
}
resource "aws_lb_listener" "http" {
  load_balancer_arn = aws_lb.main.arn
  port              = 80
  protocol          = "HTTP"
  default_action {
    type = "fixed-response"
    fixed_response {
      content_type = "text/plain"
      status_code  = "404"
      message_body = "Unknown public API path"
    }
  }
}
resource "aws_lb_listener_rule" "kv" {
  listener_arn = aws_lb_listener.http.arn
  priority     = 10
  condition {
    path_pattern { values = ["/kv"] }
  }
  action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.database.arn
  }
}
resource "aws_lb_target_group_attachment" "database" {
  for_each         = local.database_nodes
  target_group_arn = aws_lb_target_group.database.arn
  target_id        = aws_instance.database[each.key].id
  port             = 8080
}
