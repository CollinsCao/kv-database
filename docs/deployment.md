# Assignment 4 AWS environment

## Status and required topology

This repository contains Terraform and deployment/run handoff tooling. No Assignment 4 resources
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

Install AWS CLI, Python 3.12+, Java 17/Maven, Terraform 1.7+ below 2.0 and Docker. Refresh all three Learner Lab
credential values in a local named profile. Never commit credentials. Copy the
example to ignored local `infra/terraform/terraform.tfvars` and set your account,
profile, region, unique environment name and existing instance profile.

```sh
aws sts get-caller-identity --profile YOUR_PROFILE --region us-east-1
terraform fmt -check -recursive infra/terraform
terraform -chdir=infra/terraform init -backend=false
terraform -chdir=infra/terraform validate
terraform -chdir=infra/terraform test
python3 -m unittest discover -s tests/infra -v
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
The orchestration below targets the reviewed load-client CLI; that PR and its
cancellation fix must be merged before publishing/running. Graph generation and
whole-system consistency test implementations are separate pending work. Preserve
seed, hot keys, ratios, raw data, delays and image versions. Keep failures and
explain ambiguity; do not retry until results look successful.

## Deployment and experiment handoff

This section is the operator handoff. Infrastructure can be prepared before the
service PRs finish, but publishing/deployment needs the common core, both database
implementations and the corrected load client merged into a clean checkout.
The publish command rejects known scaffold markers; its check is not a substitute
for reviewing the implementations and actual test results. No services or AWS
experiments have been validated live by this tooling setup.

Use your own AWS profile/account and a separate Terraform state file in another
Learner Lab account. To operate an existing shared account, use its authorized
credentials and authoritative state; do not provision an accidental second copy.
Never send access keys/session tokens in the handoff. Keep one operator active at
a time to avoid concurrent deployments or resetting another experiment's stores.

### 1. Provision and export your environment

Follow the initialization/plan review above. Enable compute to get **five DB
instances plus one client**, and pin the first returned AMI before later applies.
After successful provisioning:

```sh
mkdir -p tmp/aws
terraform -chdir=infra/terraform output -json > tmp/aws/outputs.json
```

`outputs.json` must include `deployment`, `database_nodes`, `load_client`,
`alb_url`, `target_group_arn` and `repositories`. It contains resource identifiers,
not credentials. Do not use another account's output file. The script checks
that the active caller account and ECR account/region match this environment.

### 2. Publish images from merged source

Run commands from the repository root with Java 17 active. Select a unique ECR
tag; tags are immutable. Re-running publication with an existing tag will fail.

```sh
export AWS_PROFILE=YOUR_PROFILE
A4_COMMIT=$(git rev-parse HEAD)
A4_TAG="${A4_COMMIT}-trial1"
python3 scripts/aws/environment.py publish --outputs tmp/aws/outputs.json --tag "$A4_TAG"
```

This checks the local account, runs `mvn verify`, builds the three Dockerfiles for
`linux/amd64` from the root build context, and pushes to your Terraform-created
ECR repositories. Host pulls use `LabInstanceProfile`, never laptop credentials.
Local tests passing is not proof of cluster consistency or AWS permissions.

### 3. Render one reproducible run (offline)

Choose a row from `experiments/matrix.csv`; the run ID must be unique per trial.
The PDF specifies no fixed request count. The values below are starting settings,
not proven optimum settings. Keep request count a multiple of 100 for exact ratios.

```sh
python3 scripts/aws/environment.py render \
  --outputs tmp/aws/outputs.json --case lf-r1-w5-w10 \
  --run-id lf-r1-w5-w10-trial1 --tag "$A4_TAG" --commit "$A4_COMMIT" \
  --requests 1000 --threads 32 --hot-keys 10 --seed 42 --timeout-ms 60000 \
  --plan tmp/aws/lf-r1-w5-w10-trial1
```

Rendering makes **no AWS calls**. Review the generated `HANDOFF.md`, `run.json`
and five `.env` files. The JSON is authoritative; env files are review copies
regenerated from the plan during deployment. Do not edit one independently.
Defaults use 200 ms writes and 50 ms reads. The plan captures N/R/W, mode, ratio,
seed, threads, hot keys, commit, image tag and all node addresses. It does not
claim that the run has been executed.

### 4. Check readiness, deploy all nodes, then execute

```sh
python3 scripts/aws/environment.py check --plan tmp/aws/lf-r1-w5-w10-trial1
python3 scripts/aws/environment.py deploy --plan tmp/aws/lf-r1-w5-w10-trial1
# Run the required consistency cases with the appropriate cluster configuration
# once tests/consistency contains their real implementations.
python3 scripts/aws/environment.py run --plan tmp/aws/lf-r1-w5-w10-trial1
python3 scripts/aws/environment.py collect --plan tmp/aws/lf-r1-w5-w10-trial1
```

`check` requires all six hosts online in SSM and verifies bootstrap/Docker/AWS CLI/
Python. Cloud-init can take time after first provisioning; wait for the bootstrap
marker. `deploy` refuses to reset stores while a named load container is active,
archives prior node logs, recreates `a4-kv` on every node with the same case
configuration, verifies non-scaffold HTTP health and waits for ALB targets.
It preserves the old node image until the new one is pulled but does not roll
back a partially failed five-node deployment. Stop and fix a failure before any
run; retrying deployment resets **all five** in-memory stores again.

LF configuration makes n1 the leader; writes go directly to its private origin,
and reads use all five private node origins. LL sends reads and writes through
the public ALB. Peers use four other private origins, never themselves. Port 8080
is restricted to peer/client/ALB security groups; management uses SSM.

`run` confirms every node still has this run's deployment receipt, then starts
one AWS load-client container. Warmup writes each hot key once before timing.
It refuses an existing output directory, so retries need a new trial ID and a
fresh deployment. A client exit code 0 means the run finished, not that every
request succeeded; inspect counts/statuses in the summary. Neither failures nor
warmup requests may be silently removed from the interpretation.

SSM output appears at completion. For progress use AWS Systems Manager Run Command
or the load host's browser Session Manager terminal:

```sh
sudo docker ps --filter name=a4-load-
sudo docker logs -f a4-load-lf-r1-w5-w10-trial1
```

### 5. Execute the other 15 cases

For each matrix row, render a new trial, then deploy → run → collect sequentially.
Always redeploy/reset all five nodes between independent runs, including rows
that share N/R/W but have different ratios. Do not run the matrix concurrently.
Use the exact `run_id` column for `--case`; add a trial suffix to `--run-id`.
Repeat this workflow for all 12 LF cases and 4 LL cases. The W=1/R=1 consistency
fixture is additional to these cases and needs its own explicit test setup; the
performance renderer deliberately takes only the official 16 matrix rows.

### 6. Collect and hand over results

Raw output on the load host is `/opt/assignment4/results/RUN_ID/run/`.
Collection downloads a tar archive via bounded SSM chunks (avoiding stdout
truncation), verifies SHA-256, extracts `attempts.csv` / `summary.json`, and saves
node log tails and all three image digests under the local plan directory.
Keep the archive, its original outputs, `run.json` and `.env` review copies
together. Failed/partial runs need their logs saved through SSM before cleanup.

Handoff package per run: generated `HANDOFF.md`, run metadata, raw attempts,
summary, node logs, digests, commands and interpretation. Add the finished read/
write latency and same-key gap distributions when the analysis pipeline is ready.
The final PDF must use real run evidence; the plan is not performance evidence.
Share the whole ignored `tmp/aws/` evidence folder separately from Git.

`--profile NAME` may be passed instead of setting AWS_PROFILE. No local Session
Manager plugin is required: the script uses SSM Run Command. The browser console
Session Manager works for interactive diagnostics. If AWS credentials expire,
refresh them and inspect existing SSM command/container status before retrying;
an interrupted laptop connection does not prove the remote workload stopped.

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

## Current verification and pending execution

Offline script tests cover the exact 16-case matrix, node/peer topology, account
mismatch rejection, unique output directories, quorum/routing metadata and generated
shell syntax. Terraform validation/mock tests check resource shape without AWS.
AWS provisioning, instance bootstrap, ECR publication, SSM execution, merged-service
startup, artifact transfer and performance results still require a live run by the
person receiving this handoff. The existing component review results do not make
those live infrastructure operations verified.
