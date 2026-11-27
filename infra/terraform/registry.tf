resource "aws_ecr_repository" "application" {
  for_each             = toset(["leader-follower", "leaderless", "load-test"])
  name                 = "${local.name}/${each.key}"
  image_tag_mutability = "IMMUTABLE"
  force_delete         = var.allow_ecr_image_deletion
  image_scanning_configuration { scan_on_push = true }
  encryption_configuration { encryption_type = "AES256" }
}
