# CS6650 Assignment 4 — Replicated key-value databases

Before implementing, read [development](docs/development.md), then the relevant
part of [agreements and work plan](docs/agreements.md), and the
[component test instructions](docs/testing.md).
All detailed instructions live in `docs/`.

## Current status

The common KV core, Leader–Follower database and Java load client are implemented
and merged. The Leaderless implementation is awaiting merge; its current `main`
endpoints still return **501**.

The local Java checks pass. Whole-system consistency tests, AWS deployment, the
16 experiment runs, graphs and final report remain pending. The AWS setup and
execution handoff are documented in [deployment](docs/deployment.md). Passing
unit tests or health checks alone does not establish full-system correctness.

## Work split

| Part | Name | Deliverables |
| --- | --- | --- |
| Environment, testing and analysis | Chen-Yen Wu | Docker/AWS/Terraform, whole-system tests, experiment execution, graphs, result analysis and evidence handoff |
| Common KV core and report | TBD | Shared in-memory store, protocol/validation, delay support, unit tests and final PDF assembly from supplied evidence |
| Leader–Follower | TBD | Leader/follower coordination, three N/R/W cases, ordered replication and component unit tests |
| Leaderless | TBD | Five coordinators, W=5/R=1 replication, conflict coordination and component unit tests |
| Load client | Zongyang Li | Adapt Assignment 2 Java client, workload generation, raw metrics/stale-read instrumentation and component unit tests |

All five members explain their own contribution in the required walkthrough video.

## Project map

| Location | Purpose |
| --- | --- |
| `shared/` | Common KV engine, local-store contract, protocol types and validation |
| `services/leader-follower/` | Leader–Follower implementation |
| `services/leaderless/` | Leaderless implementation |
| `clients/load-test/` | Java read/write workload and instrumentation |
| `tests/unit/<component>/` | Component unit tests, compiled by each component’s Maven module |
| `tests/consistency/` | Whole-system Java consistency tests |
| `contracts/` | HTTP API, protocol examples, per-attempt CSV header |
| `experiments/matrix.csv` | The 16 required configuration/workload combinations |
| `infra/terraform/` | Assignment 4 AWS environment, opt-in compute |
| `scripts/aws/` | AWS deployment, isolated run plans and raw result collection |
| `docs/` | [Development](docs/development.md), [agreements](docs/agreements.md), [testing](docs/testing.md), [AWS](docs/deployment.md) |

Local quick start is in [development](docs/development.md#local-clusters).
No AWS resources have been created by this setup.
