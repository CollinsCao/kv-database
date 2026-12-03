# Development and local environment

## Start here

The source is `tmp/Assignment-4.pdf`. Requirements and implementation decisions
are consolidated in [agreements](agreements.md). Read the matching work package,
[HTTP contract](../contracts/openapi.yaml), [testing](testing.md), and
[deployment](deployment.md) before implementation. The PDF has several conflicting
examples; decisions are explicitly identified rather than presented as quotations.

Use Java 17, Maven 3.9+, Docker with Compose, and Terraform 1.7+ below 2.0 for AWS.
The pinned Spring Boot 3.5.16 / Jackson-managed / JUnit stack reuses the verified
Assignment 3 build baseline; this assignment adds no RabbitMQ dependency.

```sh
git clone git@github.khoury.northeastern.edu:wuchenyen/cs6650-assignment4.git
cd cs6650-assignment4
cp .env.example .env
mvn verify
```

Configure an SSH key with Khoury Git before cloning. Build all modules from the
root reactor; shared is a normal jar and each app builds `target/app.jar`.
After initial setup, default `verify` runs only shared protocol checks; replication
and workload implementations remain pending. Check the actual test counts.

## Local clusters

```sh
# Five nodes: leader at 8081, followers at 8082..8085.
docker compose --profile leader-follower up --build -d
curl http://localhost:8081/health
curl -i -X PUT http://localhost:8081/kv -H 'Content-Type: application/json' \
  -d '{"key":"hot-1","value":"value-1"}'
docker compose --profile leader-follower logs --tail=30
```

Initially `/health` says `implementation: scaffold` and KV routes return 501.
Implementations must replace `ScaffoldController`; do not count those responses
as working database operations. Local memory limits are 256 MiB per node.

Use `.env` for `WRITE_QUORUM_SIZE` / `READ_QUORUM_SIZE`; recreate containers after
changing values. Configure (W,R) as (5,1), (1,5), or (3,3). The extra (1,1) setup
is needed for the inconsistency test, not the 16-run performance matrix.

```sh
docker compose --profile leader-follower down
# Five equal nodes at 8091..8095. Coordination algorithm is still pending.
docker compose --profile leaderless up --build -d
curl http://localhost:8091/health
docker compose --profile leaderless down
```

Use one profile at a time for comparable local experiments. Both modes use the
same container port 8080 and public API. Laptop ports bind to loopback. There is
no local ALB; the load client must implement balanced node selection locally.
The Terraform ALB is used for Leaderless AWS runs as the assignment describes.

All stores are in memory. Restart all five processes before an independent test
or experiment; changing one process silently discards its state. Docker readiness
means HTTP startup only; wait for all five nodes before cluster tests.

## Implementation process

1. Read the [component agent checklist](testing.md#component-agent-checklist),
   then implement the relevant work package and its unit tests.
2. Keep the common protocol and env settings in sync with `docs/agreements.md`.
   Propose a shared-contract change before changing a wire field or its meaning.
3. Add component unit tests under `tests/unit/leader-follower/`,
   `tests/unit/leaderless/` or `tests/unit/load-test/`, with normal Java package
   directories. The corresponding Maven module compiles that central test tree.
   Shared protocol checks use `tests/unit/shared/`.
4. Run `mvn verify` from the root; unit checks must require no cluster/cloud.
   Whole-system consistency/integration tests use `*IT.java` under
   `tests/consistency/` and run with `mvn verify -Pintegration` after cluster setup.
   Full-system tests, AWS runs, graph generation and analysis are coordinated
   separately from component development.
5. Update the relevant existing guide with actual commands and limitations.
   Keep evidence in local `tmp/`; do not add per-service READMEs or AGENTS files.
6. Open a PR describing behavior, validation and any assumptions left unresolved.

The integration profile initially discovers zero cluster tests; it is wiring,
not completed consistency evidence. Do not turn missing tests into skipped
placeholders or replace required behaviors with returning success.

`tmp/` is excluded locally using `.git/info/exclude`, not the shared `.gitignore`.
Each fresh clone needs its own local `/tmp/` entry if private notes are added.
Build artifacts, credentials and Terraform state use the shared `.gitignore`.

## Load client

Adapted from the Assignment 2 Java client `client2` (A2 repository HEAD `df3b128`,
`client2/` last changed in `8083677`, clean working tree, checked 2026-12-03).
Carried over: per-worker in-memory request logs written to CSV only after all
workers finish, nearest-rank percentiles, and wall time measured from before the
workers start until all have joined. Not carried over: the generated OpenAPI client
(replaced by `java.net.http`), the retry loop (Assignment 4 forbids retries) and the
producer queue (replaced by a pre-generated, seeded operation list).

```sh
mvn -pl clients/load-test -am package
java -jar clients/load-test/target/app.jar --help
```

Every value that `summary.json` reports about the cluster (`--database`, `--r`, `--w`,
`--n`, delays, `--commit`, `--image`) is passed explicitly, because the client cannot
discover it. `--requests` must make `requests * write-percent / 100` a whole number,
so the timed run has exactly the requested write/read counts; a multiple of 100 works
for every matrix ratio. LF takes all five origins in `--nodes` plus `--leader`; LL takes
the ALB origin alone, or all five origins locally where there is no ALB.

A run writes `attempts.csv` and `summary.json` to `--output` (default
`tmp/results/RUN_ID`) and refuses to start if either file already exists there.
Exit codes: 0 when the run completed, even if requests failed, because failures are
measurements; 1 if it could not complete or write its output; 2 for invalid arguments.

## Configuration handoff

| Variable | Meaning |
| --- | --- |
| `PORT` | HTTP port, default 8080 |
| `NODE_ID` | Unique stable `n1`..`n5` |
| `NODE_COUNT` | Must be 5 |
| `ROLE` | LF leader/follower; LL coordinator |
| `LEADER_URL` | LF leader origin; for forwarded quorum reads |
| `FOLLOWER_URLS` | Four ordered LF follower origins, for leader replication |
| `PEER_URLS` | Four other node origins, excluding self |
| `WRITE_QUORUM_SIZE`, `READ_QUORUM_SIZE` | N/R/W configuration; LL fixed W=5/R=1 |
| `WRITE_DELAY_MS`, `READ_DELAY_MS` | 200 / 50; official experiment values must not be reduced |

The scaffold exposes these env values through Compose but does not yet implement
algorithm configuration binding. Validate origins, IDs, cardinality and quorum
values at startup when implementing each database. Bounded peer timeouts should
exceed expected 200 ms storage waits; no automatic retries. A dependency error
returns 503 and is logged without pretending a write succeeded.
