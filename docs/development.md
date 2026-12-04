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
# Five equal nodes at 8091..8095; any node coordinates writes (W=5, R=1).
docker compose --profifivele leaderless up --build -d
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

## Leaderless service

Code: `services/leaderless/`. Unit tests: `tests/unit/leaderless/` (43 tests, no network
or cluster needed): `mvn -pl services/leaderless -am test`.

### Message flow

- **Public write `PUT /kv`** — the receiving node is the Write Coordinator:
   1. reserve the next version for the key from its local store (atomic, no lock held afterwards);
   2. build one tuple `(key, value, version, writer_id=own NODE_ID, operation_id=UUID)`;
   3. send it to the four `PEER_URLS` **sequentially** via `PUT /internal/replicate`
      (each peer sleeps 200 ms, applies, answers 204);
   4. sleep 200 ms and apply locally — the coordinator writes itself **last**;
   5. return 201. Uncontended W=5 latency is about 5 × 200 ms = 1 s.
- **Public read `GET /kv`** and **`GET /local_read`** — R=1: sleep 50 ms, return this node's
  own value, never contact peers. A read that lands on a node the write has not reached yet
  returns the old value or 404: this is the inconsistency window.
- **`PUT /internal/replicate`** — sleep 200 ms, `applyIfNewer`. It never assigns a version and
  never replicates further, so there is no replication loop.

### Design decisions

- **Conflicts:** concurrent coordinators may reserve the same integer version. Every node keeps
  the maximum by `VersionedValue.ORDER` = (version, writer_id, operation_id), so all nodes pick
  the same winner regardless of arrival order. This is convergence, not linearizability.
- **No lock across peer calls:** two coordinators replicating to each other would deadlock.
- **Failures:** the first peer that fails or answers non-204 stops propagation; the error is
  logged and the client gets 503 `DEPENDENCY_FAILURE`. Peers that already applied the value
  keep it (no rollback, no retry, no hinted handoff), so a 503 means "not confirmed on all
  five", not "written nowhere".

### Configuration

Uses `NODE_ID`, `PEER_URLS` (exactly four other origins, in replication order),
`WRITE_DELAY_MS`, `READ_DELAY_MS`. `NODE_COUNT`, `WRITE_QUORUM_SIZE` and `READ_QUORUM_SIZE`
are optional but, if set, must be 5 / 5 / 1. Invalid values stop startup.

### Smoke test (after the shared `LocalStore` implementation is merged)

    docker compose --profile leaderless up --build -d
    curl -i -X PUT http://localhost:8091/kv -H 'Content-Type: application/json' \
      -d '{"key":"hot-1","value":"v1"}'
    curl -i 'http://localhost:8094/kv?key=hot-1'

### Known limitation

The app needs a `LocalStore` Spring bean from `shared/` (Common KV core). Until that is merged
the service does not start; unit tests use an in-memory test double instead.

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
