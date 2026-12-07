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
Default `verify` runs the shared-core, both database and load-client unit suites.
The current merge/execution status is in the root [README](../README.md#current-status).
Check actual Surefire counts; an empty integration suite is not verification.

## Local clusters

```sh
# Five nodes: leader at 8081, followers at 8082..8085.
docker compose --profile leader-follower up --build -d
curl http://localhost:8081/health
curl -i -X PUT http://localhost:8081/kv -H 'Content-Type: application/json' \
  -d '{"key":"hot-1","value":"value-1"}'
docker compose --profile leader-follower logs --tail=30
```

Both merged database implementations expose the real KV protocol and use the
shared in-memory store. If an older checkout/image returns 501 or reports
`implementation: scaffold`, rebuild from the merged code. A health response alone
does not prove cluster consistency. Local memory limits are 256 MiB per node.

Use `.env` for `WRITE_QUORUM_SIZE` / `READ_QUORUM_SIZE`; recreate containers after
changing values. Configure (W,R) as (5,1), (1,5), or (3,3). The extra (1,1) setup
is needed for the inconsistency test, not the 16-run performance matrix.

```sh
docker compose --profile leader-follower down
# Five equal nodes at 8091..8095; any node coordinates writes (W=5, R=1).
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
   `tests/consistency/` and run with the integration profile and matching test class after cluster setup
   (see [testing](testing.md)).
   Full-system tests, AWS runs, graph generation and analysis are coordinated
   separately from component development.
5. Update the relevant existing guide with actual commands and limitations.
   Keep evidence in local `tmp/`; do not add per-service READMEs or AGENTS files.
6. Open a PR describing behavior, validation and any assumptions left unresolved.

The integration classes run against an explicitly configured cluster; select the
class matching its mode and W/R as shown in [testing](testing.md). Missing
configuration or missing consistency observations fail rather than being skipped.

`tmp/` is excluded locally using `.git/info/exclude`, not the shared `.gitignore`.
Each fresh clone needs its own local `/tmp/` entry if private notes are added.
Build artifacts, credentials and Terraform state use the shared `.gitignore`.

## Shared core and Leader–Follower

The shared module supplies `InMemoryLocalStore`, strict protocol mapping, version
types and injectable delay support. Spring Boot auto-configuration supplies the
store unless one is explicitly registered. Store methods use short per-key
synchronization and never hold a lock across peer calls or simulated delays.
Only the coordinator reserves versions; replica receipt applies supplied tuples.

LF uses ordered per-key replication lanes on an executor with 8 workers and a
64-task queue. A W=1 acknowledgment precedes the remaining propagation, but later
writes to that same key still wait behind its ordered background work. This can
make hot-key throughput slower than an estimate based only on the first write's
200 ms acknowledgment. Runtime reads/writes follow the agreed delay placement.

For LF R=3 the leader queries three followers; R=5 includes itself and four
followers. R=1 is local to the addressed node. Public follower reads forward to
the leader for R>1; follower public writes return 409. The PDF interpretations
and full semantics remain in [agreements](agreements.md).

Historical LF audit/progress notes record earlier branch states. They are not
the authoritative current dependency or verification status; use these guides
and the README. Component tests do not replace whole-system or AWS experiments.

## Leaderless service

Code: `services/leaderless/`. Unit tests: `tests/unit/leaderless/` (45 tests, including in-process HTTP
transport regressions; no external cluster needed): `mvn -pl services/leaderless -am test`.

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
delays, `--commit`, `--image`) is passed explicitly, because the client cannot
discover it; N is fixed at 5, as the assignment requires. `--requests` must make `requests * write-percent / 100` a whole number,
so the timed run has exactly the requested write/read counts; a multiple of 100 works
for every matrix ratio. LF takes all five origins in `--nodes` plus `--leader`; LL takes
the ALB origin alone, or all five origins locally where there is no ALB.

A run writes `attempts.csv` and `summary.json` to `--output` (default
`tmp/results/RUN_ID`) and refuses to start if either file already exists there.
Exit codes: 0 when the run completed, even if requests failed, because failures are
measurements; 1 if it could not complete or write its output; 2 for invalid arguments.

### Workload and same-key clustering

The client builds exactly `writes` writes and `reads` reads, shuffles them with
`java.util.Random(seed)` (its algorithm is fixed by the Java specification, so a seed
gives the same sequence on any JVM), and assigns each a key drawn uniformly from the
hot keys `hot-1`..`hot-K`. The seed reproduces the operation list, not concurrent
request start/completion order. Workers claim entries through a shared counter,
but scheduling and server delays affect actual overlap. A small hot-key set
promotes repeated same-key operations; use the recorded timings to establish
how closely reads and writes really interleave. `gap_ns` and `previous_op_same_key` measure how closely.

With `--warmup true` (the default) each key is written once, sequentially, before the
timed run. Successful warmup writes establish acknowledged references; failed
warmup writes do not. Inspect `warmup.ok` and `warmup.failed` before interpreting
no-reference reads. Warmup requests are excluded from the timed CSV.

### Local runs

Start one Compose profile (see [Local clusters](#local-clusters)) with the W/R in `.env`
that you pass as `--w`/`--r`, then:

```sh
java -jar clients/load-test/target/app.jar --run-id local-lf-r1-w5-w10 \
  --database leader-follower --leader http://localhost:8081 \
  --nodes http://localhost:8081,http://localhost:8082,http://localhost:8083,http://localhost:8084,http://localhost:8085 \
  --r 1 --w 5 --write-percent 10 --requests 1000 --threads 32
java -jar clients/load-test/target/app.jar --run-id local-ll-r1-w5-w10 \
  --database leaderless \
  --nodes http://localhost:8091,http://localhost:8092,http://localhost:8093,http://localhost:8094,http://localhost:8095 \
  --r 1 --w 5 --write-percent 10 --requests 1000 --threads 32
```

Progress is printed every 10 s from the start of the timed run; the warmup before it
takes about one write latency per hot key. The AWS commands for the 16 matrix rows
are in [deployment](deployment.md#deployment-and-experiment-handoff); the
[manual CLI reference](deployment.md#load-client-runs) is also available. Test
with JDK 17, the image runtime. The client times out a copy of its response future
and cancels the original pending exchange; tests cover both bounded body waits
and actual connection cancellation.

### Output: `attempts.csv`

One row per timed request, failures included, ordered by `request_id`, with exactly
the columns of [attempts-header.csv](../contracts/attempts-header.csv). An absent value
is an empty field, never 0. Fields containing a comma, quote or line break are quoted
(RFC 4180).

| Column | Meaning |
| --- | --- |
| `run_id` | `--run-id` |
| `request_id` | 0-based position in the seeded sequence |
| `key`, `operation` | hot key; `read` or `write` |
| `target_node` | origin the client sent to: a node, or the ALB for LL on AWS |
| `coordinator_node` | `node_id` from the reply; empty without a parsed reply (failures, 404) |
| `start_epoch_ms` | wall-clock start, for correlating with server logs only |
| `start_offset_ns`, `end_offset_ns` | monotonic, nanoseconds since the timed run began |
| `latency_ns` | `end_offset_ns - start_offset_ns`; for a timeout, about `--timeout-ms` |
| `http_status` | empty if no complete response arrived (timeout, transport failure) |
| `returned_version`, `returned_writer_id`, `returned_operation_id` | tuple of a successful reply: the stored value for a read, the acknowledged write for a write |
| `reference_*_at_start` | highest acknowledged tuple for the key when the request started; empty if none |
| `stale` | reads only: `true` if the reply was older than the reference, or 404 while a reference existed; `false` if equal or newer; empty if there was no reference or the read failed. Writes: empty |
| `previous_op_same_key` | `read`/`write` of the previous timed operation started on this key by any worker; empty for the key's first |
| `gap_ns` | nanoseconds between that operation's start and this one's; empty (not 0) for the key's first |
| `inflight_write_at_start` | `true` if a write to the key had been sent but not answered when this request started |
| `error` | empty on success; otherwise `http_<status>[:<error code>]`, `timeout: …`, `transport: …` or `protocol: …` |

Staleness compares `(version, writer_id, operation_id)` with the shared
`VersionedValue.ORDER`. The reference is the maximum acknowledged tuple, updated
atomically when a write's 201 arrives; a read is judged only against what was
acknowledged when it started, never relabeled by a later acknowledgement. A read
during an unacknowledged write may return either value without being stale; filter on
`inflight_write_at_start` to separate those. For the interval graph, rows with an empty
`gap_ns` have no interval; `previous_op_same_key` = `write` with `operation` = `read`
selects read-after-write intervals.

### Output: `summary.json`

Counted from the same rows as `attempts.csv`, so the files cannot disagree. Keys:

- Settings: `run_id`, `database`, `n`, `r`, `w`, `write_percent_requested`,
  `read_percent_requested`, `seed`, `hot_keys`, `threads`, `timeout_ms`,
  `write_delay_ms`, `read_delay_ms`, `commit`, `image`, `java_version`, `nodes`, `leader`.
- `requested` and `observed`: `total`, `writes`, `reads`; `observed.write_percent` is
  computed from what ran.
- `started_at_epoch_ms`, `wall_time_ms` (from before the workers start until all finish),
  `attempts_per_second`, `successful_per_second`.
- `successful` (outcome `ok`) and `unsuccessful` (everything else, 404s included).
- `outcomes.read|write|all`: counts of every outcome, zeros included: `ok`, `not_found`
  (404 read with a contract Error body), `unavailable` (503), `other_http` (e.g. 409,
  400, 502, or a 404 without an Error body such as the ALB's own), `timeout`,
  `transport`, `protocol` (expected status, body not matching the contract).
- `latency_ms.read|write.all|ok`: `count`, `mean_ms`, `median_ms`, `p95_ms`, `p99_ms`,
  `p999_ms`, `min_ms`, `max_ms` (nearest rank); `all` includes failures, `ok` only
  successes; `null` when there were none.
- `staleness`: `reads`, `judged` (= `stale` + `fresh`, the denominator of `stale_rate`),
  `stale`, `fresh`, `no_reference`, `not_judged` (failed reads), `stale_not_found`,
  `stale_rate` (`null` if nothing was judged), `reads_with_inflight_write_at_start`,
  `stale_with_inflight_write_at_start`, and `by_node`: `judged` and `stale` per replying
  `node_id`, i.e. stale reads from followers or non-coordinator nodes. A 404 Error body
  has no `node_id`, so judged 404s count under `unattributed`; for LF, `target_node` in
  `attempts.csv` still identifies their node.
- `node_distribution.target|coordinator.read|write`: request counts per target origin
  and per replying `node_id`.
- `warmup`: `enabled`, `writes`, `ok`, `failed`.

### Synthetic fixtures

[`experiments/fixtures/synthetic-lf-r1-w1-w10/`](../experiments/fixtures/synthetic-lf-r1-w1-w10/)
holds an `attempts.csv` and `summary.json` written by the real client code against a
**simulated** LF W1/R1 cluster with simulated time, for developing the plotting pipeline.
They contain stale reads, stale 404s, a 503, a timeout, a transport failure and a
write-latency tail. They are not measurements: never use them in the report. They are
single-threaded, so `inflight_write_at_start` is always `false`; use a local run for
that column. `SyntheticFixturesTest` fails when they no longer match the client's output;
after an intentional format change, regenerate them:

```sh
mvn -pl clients/load-test -am test -Dtest=SyntheticFixturesTest -Dfixtures.update=true \
  -Dsurefire.failIfNoSpecifiedTests=false
```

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

Compose supplies these settings; both databases validate startup configuration.
LF requires n1 as leader and n2..n5 as followers, with one supported R/W pair.
LL fixes N=5/W=5/R=1 and requires four distinct peer origins. Peer transports use
five-second complete-response deadlines, including stalled bodies, and cancel the
original exchange on timeout. No automatic retries; dependency failures are logged
and return 503. Use the fixed 200/50 ms delays for final experiments.
