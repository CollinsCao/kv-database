# Requirements, protocol and work packages

## Assignment 4 requirements

Implement two Java in-memory databases with the identical KV API: Leader–Follower
(one leader/four followers) and Leaderless (five possible write coordinators).
Deploy five database EC2 instances plus an AWS load-client instance, Dockerfiles,
Spring Boot configuration and Terraform. Leaderless uses an ALB over all five
nodes. LF writes go directly to the leader; reads may reach any node.

The official performance cases are LF W=5/R=1, LF W=1/R=5, LF W=3/R=3 and LL
W=5/R=1. Run each at write/read percentages 1/99, 10/90, 50/50 and 90/10:
[16-run matrix](../experiments/matrix.csv). The PDF does not specify a fixed
request count; do not import Assignment 3's 200000 requirement. Choose a recorded
count/duration suitable for slow writes, and hold it comparable across cases.

A write incurs 200 ms per storage action; a node receiving a read incurs 50 ms.
Required consistency tests, performance artifacts and video/report evidence are
listed in [testing](testing.md). All nodes may be assumed available; dependency
failure still needs a logged error and HTTP 503. No recovery, hinted handoff or
automatic retry is required. No filesystem persistence.

## Explicit interpretations of ambiguous PDF examples

- Use **PUT /kv** for writes. The PDF's single POST example conflicts with its
  repeated PUT requirements. POST support is optional and cannot replace PUT.
- Use **GET /kv?key=...** and **GET /local_read?key=...**; the PDF does not specify
  how a GET carries the key. URL-encode keys. `local_read` reads only that node.
- For **LF R=3**, follow the specific sentence requesting **three followers**:
  the leader queries three followers sequentially and returns their maximum.
  For R=5 it reads itself and four followers. R=1 reads the addressed node only.
  This is a project interpretation of conflicting wording, not a claim that
  R always excludes or includes the leader. Confirm any course clarification
  before changing it; update tests/client together if clarified.
- The PDF says the leader's 200 ms comes after follower sends, but W=1 requires
  acknowledgment before all followers finish. Treat that ordering as applicable
  to the **acknowledged follower prefix**, not all four followers for every W.
  At W=1 the leader's own 200 ms completes first; remaining sends are background.
  Otherwise acknowledging W=1 would incorrectly behave like W=5.
- Leaderless propagation order is not explicitly specified. Use sequential peer
  writes, then a 200 ms local write, giving an observable update window and about
  1 second for W=5 without contention. Record this choice in the report.

## Shared HTTP and data contract

[OpenAPI](../contracts/openapi.yaml) is the machine-readable wire definition.
Shared Java records and interfaces live in `shared/`. Both databases use:

| Operation | Request | Success | Failure |
| --- | --- | --- | --- |
| PUT `/kv` | JSON string `key`, string `value` | 201: key/version/writer_id/operation_id/node_id | 400 invalid input; 503 dependency failure |
| GET `/kv?key=...` | Nonempty string key | 200: key/value/version/writer_id/operation_id/node_id | 404 missing; 400 invalid; 503 incomplete quorum |
| GET `/local_read?key=...` | Nonempty string key | Same value response, only local store | 404 absent; 400 invalid |
| PUT `/internal/replicate` | key/value/version/writer_id/operation_id | 204 applied or ignored as older/equal | 400 invalid; 503 failed processing |
| GET `/health` | None | 200 process status | Not a cluster consistency check |

Keys cannot be empty. A whitespace-only key is nonempty and allowed. Empty-string
values are valid; null/missing values and non-string values are invalid. Versions
are positive integers (Java long); first write is version 1. Reject unknown fields
and implicit scalar coercions. Use the configured Jackson mapper rules when
binding HTTP payloads. Error bodies contain string `error` and `message` fields.

The coordinator assigns `operation_id` once per write and keeps it unchanged
through replication. `writer_id` is the assigning node; `node_id` in a public
response identifies the responding/coordinating node. Peers must apply the supplied
version without incrementing it or triggering another replication round.

Use concurrent state and short per-key critical sections. Never hold a local
store lock across peer HTTP calls: concurrent coordinators could deadlock. Never
roll back an already-applied write after partial replication failure. Return 503
for missing confirmations and preserve that ambiguity in experiment output.

## Leader–Follower algorithm agreement

Only the leader assigns versions, serialized per key. Writes sent directly to a
follower return 409 `NOT_LEADER` (same error-body shape), rather than secretly
coordinating a second leader. Add this response to the component's API when
implementing it. Ordered propagation of all versions for a given key must prevent
background W=1 updates being overtaken by a later write to that key.

Writes replicate to **all four followers**, even when fewer acknowledgements are
required. Send follower updates sequentially. After W-1 follower acknowledgements,
complete the leader's 200 ms local storage action and return 201; send the
remaining followers asynchronously in the same per-key ordering lane. Do not
wait for all followers before returning a W=1 response. At W=5 expect roughly
4 follower waits plus 1 leader wait = 1 second without contention. Replica receipt
sleeps 200 ms before responding; the implementation must make the actual local
update point explicit and support tests of the propagation window.

Every read incurs the node's 50 ms. R=1 uses only the addressed node. For R>1,
public reads arriving at followers forward to the leader; the leader sequentially
queries local-only endpoints according to the explicit R selection above. Internal
local reads must never forward back into the quorum path. A local 404 is a valid
absence response, not a network failure; collect all required replies, pick the
maximum version present, and return 404 only if all selected nodes lack the key.
A follower forwarding a public read still incurs its own 50 ms before returning.

## Leaderless algorithm agreement

Every node can coordinate writes; distribute client requests through the AWS ALB.
For a key, reserve the next version from the local maximum/observed clock under a
short atomic section. Preserve monotonically increasing local observations.
Concurrent coordinators can assign the same integer version; resolve equal-version
conflicts deterministically by `(version, writer_id, operation_id)` in that order.
`VersionedValue.ORDER` defines this ordering for identical keys. Nodes ignore older
values, and distinct non-overlapping writes after a completed W=5 write increment
the shared observed version. Do not claim globally unique concurrent integers or
linearizability without a stronger coordination algorithm.

Sequentially replicate to all four peers and finish the local 200 ms storage action
before returning 201. Each receiver applies the same supplied tuple and incurs
200 ms. Public GET is local-only, waits 50 ms and returns its local value. There
must be no public-to-public replication loop. Reads while a write is in flight
may differ; after its acknowledgement, an isolated write should be visible on all
nodes. Tests must separate this from other concurrent writers overwriting it.

## Workload and measurement agreement

Adapt the Assignment 2 **Java** load client, recording its actual source/commit
before copying code. The merged Java client's provenance is recorded in
[development](development.md#load-client). Use a small configurable hot-key set (suggested initial 10) and a seed.
Generate exact requested write/read counts, shuffle deterministically, then use a
bounded worker pool and persistent HTTP clients. Record requested versus observed
ratios. Make request count, threads, hot-key count and seed configurable.

LF writes target the leader; public reads round-robin across five nodes, preserving
R semantics through forwarding when needed. LL reads and writes use the AWS ALB;
local tests round-robin across five origins. Count observed responding node IDs
to demonstrate distribution. Do not use sticky sessions or retry failed requests.

For every request, produce the columns in
[attempts-header.csv](../contracts/attempts-header.csv). Use monotonic timestamps
for latency and intervals, plus wall-clock start for correlation. Each key has
an atomic last-operation-start timestamp; `gap_ns` is the gap between consecutive
operation starts on that key across all workers. `previous_op_same_key` permits
a separate read-after-write/write-after-read interval plot. First observations
have blank gap fields, not zero. Document which interval population is graphed.

Snapshot the highest **acknowledged** per-key reference tuple at read start. Mark
a successful read stale if its returned tuple is lower; 404 is stale when a
reference existed at start. Update reference on successful writes using atomic
maximum, never blind assignment in completion order. Record comparison metadata
so equal-version conflicts can be analyzed. If no acknowledged reference existed,
do not invent a staleness verdict. Report denominator/classification counts,
404s, 503s, timeouts, transport failures and coordinator/target IDs separately.

A read during an unacknowledged write may differ across nodes without being stale
relative to an acknowledged reference. Record `inflight_write_at_start` separately;
the controlled consistency-window tests demonstrate that divergence. Do not use
a future write acknowledgement to retroactively label an earlier read stale.
This oracle is an experimental definition, not a proof of linearizability.

Outputs per run: `attempts.csv`, `summary.json`, graph-ready latency/interval data,
node-distribution counts and configuration metadata. Summary must contain successful
and unsuccessful requests, wall time from before worker start until all complete,
attempts/second, separate read/write counts and latency statistics, stale counts
and denominators, exact N/R/W, ratio, seed, key count, threads, delays, commit and
image identifiers. Preserve all failures; retries default to zero.

## Development work packages

### Common KV core and report — `shared/` and `report/`

Implement the thread-safe in-memory per-node KV engine behind `LocalStore`, the
shared wire validation/serialization, and injectable read/write delay support.
Add unit tests under `tests/unit/shared/` for empty values/missing keys, atomic
local clock reservations, tuple ordering, duplicate/out-of-order application,
concurrent access and delay support. Keep this module reusable by both databases.
It owns local storage primitives, not quorum selection or peer HTTP coordination.

`LocalStore.get` is a pure local lookup. `applyIfNewer` atomically retains the
maximum tuple for a key and advances its observed local version clock even when
appropriate concurrent metadata resolves the winner. `reserveNextVersion` reserves
one integer above that key's maximum observed/reserved version, initially 1.
Only the LF leader or LL write coordinator calls reservation; replica reception
never assigns a new version. Do not wrap overflow back to a valid-looking number.
Storage methods have no embedded sleeps: expose injectable delay support and
let each database apply it once at the specified read/write points. This avoids
double delays when coordination calls the storage primitives.

This smaller algorithm part also assembles the PDF from supplied implementation
explanations, finished graphs, results and analysis. Coordinate the walkthrough
video/submission checklist. It does not own the full-system experiment campaign,
graph generation or interpretation of results. Create report sources when ready.

### Leader–Follower — `services/leader-follower/`

Maintain the implementation using the shared LocalStore/protocol contracts and
implement config validation, ordered replication lanes, the three quorum cases,
forwarding/local reads, leader version assignment and dependency errors. Add deterministic component unit tests
under `tests/unit/leader-follower/`, including acknowledgement thresholds, ordered
background replication and the local-read behavior required for consistency tests.
Supply exact startup/configuration commands and an explanation of message flows.
Help debug failures reported by whole-system testing.

### Leaderless — `services/leaderless/`

Maintain the implementation using the shared LocalStore/protocol contracts and
implement five equivalent coordinators, W=5/R=1, peer/internal endpoint isolation,
coordinator version reservation, conflict coordination, local reads and errors.
Add component unit tests under `tests/unit/leaderless/` for coordination, conflict
ordering, no recursive fanout and behavior during propagation. Supply startup
commands and a technical explanation; help debug reported integration failures.

### Load client — `clients/load-test/`

Adapt the Assignment 2 Java client and implement the agreed workload, routing,
staleness oracle, per-request CSV and summary output. Add deterministic unit tests
under `tests/unit/load-test/` for ratios, hot-key behavior, reference-version
accounting, node selection, timestamps and bounded complete-response timeouts.
Supply exact CLI commands for the 16 matrix rows, output-format documentation and
small synthetic fixtures that support development of the analysis pipeline.

This component generates raw measurements and summary statistics. AWS experiment
execution, plotting scripts, graphs and interpretation of measured results are
handled in the whole-project testing/analysis part. Help debug instrumentation
issues without silently filtering failures or rewriting measured results.

### Environment, testing and analysis — root configuration and `infra/terraform/`

Maintain shared builds/Compose/protocol settings and Terraform; deploy five
node hosts and one client and configure the Leaderless ALB. Develop and execute
the required whole-system consistency cases in `tests/consistency/` (LF-1, LF-2,
LF-3 and LL-1), end-to-end checks and all 16 AWS performance runs.

Own the graph-generation pipeline and analysis of read/write latency distributions,
same-key intervals, stale-read rates and node distribution. Record configuration,
seeds, delays, image versions, raw measurements and reproducible failure evidence.
Return component failures for fixes and rerun affected tests after integration.
Stop resources after daily use.

Hand over the validated results, finished graphs, analysis notes, commands and
run metadata to support final PDF assembly. Final report writing/assembly belongs
to the common KV core/report part. Do not present hypothetical values as measurements.

## Handoff boundaries

- Component development includes implementation, unit tests, reproducible startup
  commands, a technical explanation, and debugging support for reported failures.
- Unit tests live centrally under `tests/unit/<component>/`; they are executed by
  their own component Maven module, not by the cluster-test module.
- Whole-system tests live under `tests/consistency/`; graph tooling can be added
  under `scripts/` when implemented. Raw results and figures live under local
  `tmp/results/RUN_ID/` and are handed off separately because that folder is ignored.
- Report assembly uses the supplied results/graphs/analysis and all component
  explanations, checks consistency of run IDs and figures, and produces the PDF.

The four development parts use the shared contracts as their boundary. Both
replication implementations can develop coordination against a mocked LocalStore
and peer transport while the common core is implemented. Full service integration
requires the real common core; complete AWS runs need both databases and the
client. Do not duplicate the local storage engine in both service implementations.
All five contributors must appear in walkthrough videos explaining their own
code and its tricky/error cases.
