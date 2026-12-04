# Assignment 4 AWS environment

## Status and required topology

This repository contains Terraform configuration only. No Assignment 4 resources
have been provisioned, bootstrapped or benchmarked by this setup. Validate locally
before spending Learner Lab credits. Assignment 3 infrastructure/state is separate.

The PDF requires **five database EC2 instances**, with a distinct Java service
container on each, **one AWS load-client EC2 instance**, and a Leaderless ALB
whose target group contains all five nodes. Five containers on one EC2 host are
useful locally but do not meet that AWS infrastructure requirement.

This template provides a dedicated VPC, two public subnets/AZs, an HTTP ALB,
three ECR repositories, and optional six hosts. DB nodes use t3.micro, client
uses t3.small. Each has an encrypted 12 GiB root disk, IMDSv2, Docker and SSM.
Use existing `LabInstanceProfile` in Learner Lab; Terraform creates no IAM roles.
No RabbitMQ, CCA, shopping cart, or Assignment 3 resources are needed.

The nodes have public IPs for outbound connectivity, but HTTP 8080 is reachable
only from peer DB nodes, the load-client security group and ALB. SSM is used for
management; SSH is closed. LF writes go to the leader's private IP; LF reads use
node private IPs. LL client reads/writes use the ALB. Internal replication/local
read calls use private origins. ALB forwards `/kv` only; internal routes are not
intended as public ALB entry points.

## Initialize a separate environment

Install AWS CLI, Terraform 1.7+ below 2.0 and Docker. Refresh all three Learner Lab
credential values in a local named profile. Never commit credentials. Copy the
example to ignored local `infra/terraform/terraform.tfvars` and set your account,
profile, region, unique environment name and existing instance profile.

```sh
aws sts get-caller-identity --profile YOUR_PROFILE --region us-east-1
terraform fmt -check -recursive infra/terraform
terraform -chdir=infra/terraform init -backend=false
terraform -chdir=infra/terraform validate
terraform -chdir=infra/terraform test
```

Mock Terraform tests contact no AWS APIs. Use an independent local state path;
do not copy Assignment 3's `.terraform/`, state, tfvars or resource identifiers.

```sh
terraform -chdir=infra/terraform init -reconfigure -backend-config="path=a4-team.tfstate"
terraform -chdir=infra/terraform plan -out=deploy.tfplan
terraform -chdir=infra/terraform show deploy.tfplan
# Apply only after checking identity, allowed instance types, costs and the plan.
terraform -chdir=infra/terraform apply deploy.tfplan
terraform -chdir=infra/terraform output
```

`enable_compute=true` creates five node hosts and one client. False still creates
billable networking/ALB infrastructure; it is not a free dry run. Switching an
existing environment to false destroys hosts/disks; stop instances to pause.
Pin the returned AMI ID in local tfvars after initial provisioning so later
"latest AMI" changes do not replace hosts. Provider lock checksums are committed.

## Deploy implementations when ready

Use Terraform's repository URLs and private node origins. Build from the repository
root because Dockerfiles need `shared/` and the root reactor:

```sh
docker build --platform linux/amd64 -f services/leader-follower/Dockerfile -t YOUR_LF_IMAGE:COMMIT .
docker build --platform linux/amd64 -f services/leaderless/Dockerfile -t YOUR_LL_IMAGE:COMMIT .
docker build --platform linux/amd64 -f clients/load-test/Dockerfile -t YOUR_CLIENT_IMAGE:COMMIT .
```

Authenticate to your own ECR registry with AWS CLI, push immutable commit tags,
then pull on hosts using their instance role. Do not copy laptop credentials onto
hosts. On each node run the selected image on `-p 8080:8080 --memory 512m` and set
its unique NODE_ID, peers, role/leader URL and agreed N/R/W/delays. Bootstrapping
installs Docker/SSM only; Terraform does not deploy application containers.

For LF deploy one leader plus four followers. For LL deploy five identical
coordinator implementations, using peer URLs excluding self; send client traffic
through ALB without stickiness. Confirm actual per-node request distribution.
A healthy scaffold still returns 501, so also verify a KV write/read before any
consistency or performance claim. Run all required consistency cases before the
16 performance experiments.

The client commands are in [Load client runs](#load-client-runs); graph-generation
commands must be supplied by their implementation. Preserve configured seed, hot-key
count, ratios, per-request raw data, delays, image digests, and configuration before
replacing processes. Reset all five node stores between cases. Keep failure metrics
and explain ambiguity; do not retry until the results look successful.

## Load client runs

Run these on the client host. Before each row, restart all five nodes with that row's
database and `WRITE_QUORUM_SIZE`/`READ_QUORUM_SIZE`, so every run starts from empty
stores and the `--r`/`--w` recorded in `summary.json` match the cluster. The image runs
as uid 10001, so the host results directory must be writable by it.

```sh
CLIENT_IMAGE=YOUR_CLIENT_IMAGE:COMMIT      # pushed client image
SERVER_COMMIT=COMMIT                       # commit the node images were built from
SERVER_IMAGE=YOUR_NODE_IMAGE@sha256:DIGEST # node image actually running
LF_LEADER=http://NODE1_PRIVATE_IP:8080
LF_NODES=$LF_LEADER,http://NODE2_PRIVATE_IP:8080,http://NODE3_PRIVATE_IP:8080,http://NODE4_PRIVATE_IP:8080,http://NODE5_PRIVATE_IP:8080
LL_ALB=http://ALB_DNS_NAME                 # from terraform output
REQUESTS=1000 THREADS=32 TIMEOUT_MS=60000  # suggested; set the agreed values

mkdir -p ~/results && sudo chown 10001:10001 ~/results
run() { # run RUN_ID ARGS... : one matrix row
  docker run --rm -v ~/results:/results "$CLIENT_IMAGE" --run-id "$1" --output "/results/$1" \
    --requests "$REQUESTS" --threads "$THREADS" --timeout-ms "$TIMEOUT_MS" \
    --commit "$SERVER_COMMIT" --image "$SERVER_IMAGE" "${@:2}"
}
lf() { run "$1" --database leader-follower --nodes "$LF_NODES" --leader "$LF_LEADER" "${@:2}"; }
ll() { run "$1" --database leaderless --nodes "$LL_ALB" "${@:2}"; }

# Leader-Follower W=5 R=1
lf lf-r1-w5-w1  --r 1 --w 5 --write-percent 1
lf lf-r1-w5-w10 --r 1 --w 5 --write-percent 10
lf lf-r1-w5-w50 --r 1 --w 5 --write-percent 50
lf lf-r1-w5-w90 --r 1 --w 5 --write-percent 90
# Leader-Follower W=1 R=5
lf lf-r5-w1-w1  --r 5 --w 1 --write-percent 1
lf lf-r5-w1-w10 --r 5 --w 1 --write-percent 10
lf lf-r5-w1-w50 --r 5 --w 1 --write-percent 50
lf lf-r5-w1-w90 --r 5 --w 1 --write-percent 90
# Leader-Follower W=3 R=3
lf lf-r3-w3-w1  --r 3 --w 3 --write-percent 1
lf lf-r3-w3-w10 --r 3 --w 3 --write-percent 10
lf lf-r3-w3-w50 --r 3 --w 3 --write-percent 50
lf lf-r3-w3-w90 --r 3 --w 3 --write-percent 90
# Leaderless W=5 R=1, through the ALB
ll ll-r1-w5-w1  --r 1 --w 5 --write-percent 1
ll ll-r1-w5-w10 --r 1 --w 5 --write-percent 10
ll ll-r1-w5-w50 --r 1 --w 5 --write-percent 50
ll ll-r1-w5-w90 --r 1 --w 5 --write-percent 90
```

Each run writes `~/results/RUN_ID/attempts.csv` and `summary.json`, documented in
[development](development.md#output-attemptscsv), and refuses to overwrite an existing
run: to repeat one, move the old directory aside or use a new run ID. All other
settings keep their defaults (10 hot keys, seed 42, warmup on, 200/50 ms delays).

Suggested `TIMEOUT_MS=60000`: in a local smoke test at W=5 with 90 % writes, queued
writes took up to about 22 s, close to the 30 s default.

## Stop, resume and cleanup

After daily use, export needed evidence, stop all six instances and verify they
are stopped. ALB, public IP, disks and ECR may still consume credits. Ending a
Learner Lab session does not establish that all resources were removed.

```sh
aws ec2 stop-instances --instance-ids NODE1 NODE2 NODE3 NODE4 NODE5 CLIENT --profile YOUR_PROFILE --region us-east-1
aws ec2 wait instance-stopped --instance-ids NODE1 NODE2 NODE3 NODE4 NODE5 CLIENT --profile YOUR_PROFILE --region us-east-1
```

To resume, start those same instances, wait for SSM/Docker, refresh Terraform
outputs, then restart/configure all five stores as a fresh experiment. Never
continue an old in-memory run after stopping nodes. Public IPs can change.

To delete only this environment, use its own checkout/state, review
`terraform plan -destroy` and then apply the reviewed plan. Destruction deletes
root disks; export evidence first. Nonempty ECR repositories intentionally block
deletion unless explicit image deletion is enabled. Do not destroy Assignment 3
resources or reuse their state as part of Assignment 4 cleanup.
