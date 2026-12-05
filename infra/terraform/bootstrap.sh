#!/bin/bash
set -euo pipefail
exec > >(tee -a /var/log/assignment4-bootstrap.log) 2>&1
dnf install -y docker awscli-2 python3
mkdir -p /etc/docker
cat > /etc/docker/daemon.json <<'JSON'
{"log-driver":"json-file","log-opts":{"max-size":"10m","max-file":"3"}}
JSON
systemctl enable --now docker
systemctl enable --now amazon-ssm-agent
usermod -aG docker ec2-user
install -d -o ec2-user -g ec2-user /opt/assignment4
docker version
touch /opt/assignment4/bootstrap-complete
