# Tests, experiments and submission evidence

## Existing checks versus pending work

`mvn verify` builds the five-module reactor and runs the shared-core, LF,
LL and load-client unit suites. All four implementations are merged. The root
[README](../README.md#current-status) records current execution status.

The cluster-test module contains four executable Java consistency cases, shared
between JUnit integration tests and a runnable test container. All four passed
against the five-host AWS cluster on December 7, 2026. All 16 formal experiments
also completed: 32,000 successful requests, zero failed requests and zero stale-after-ack
reads out of 19,920 judged reads. Deployment smoke runs are separate evidence.

Component development includes unit tests in these central directories:

| Component | Unit test source directory |
| --- | --- |
| Common KV core and protocol | `tests/unit/shared/` |
| Leader–Follower | `tests/unit/leader-follower/` |
| Leaderless | `tests/unit/leaderless/` |
| Load client | `tests/unit/load-test/` |

Use normal Java package subdirectories inside each source root. Each component's
Maven `testSourceDirectory` points here; these unit tests are run by default
`mvn verify`. Do not put new tests under component-local `src/test/java`.

Whole-project testing includes the four required cluster consistency scenarios,
end-to-end checks, AWS load runs, graph production and result analysis.
Cluster-dependent Java `*IT.java` tests go under
`tests/consistency/src/test/java/com/cs6650/consistency` and use the integration
profile. Component development supplies deterministic unit coverage and helps
reproduce/debug failures; it does not own executing the full experiment matrix.
Run only the integration class matching the current cluster configuration.
`TEST_NODE_URLS` lists five reachable origins in node order; the first is the LF
leader. Use the actual 200/50 ms delays. Set/recreate all five containers before
changing W/R; the testing code does not silently reconfigure a supplied cluster.

| Cluster configuration | JUnit class | Runnable probe argument |
| --- | --- | --- |
| LF W=5/R=1 | `LeaderFollowerStrongIT` (two tests) | `lf-w5` |
| LF W=1/R=1 | `LeaderFollowerWeakIT` | `lf-w1` |
| LL W=5/R=1 | `LeaderlessIT` | `ll-w5` |

For example, with the LF W=5/R=1 local profile running:

```sh
TEST_NODE_URLS=http://localhost:8081,http://localhost:8082,http://localhost:8083,http://localhost:8084,http://localhost:8085 \
mvn -pl tests/consistency -am verify -Pintegration -Dit.test=LeaderFollowerStrongIT
```

For the LF weak case, recreate the LF profile with W=1/R=1 and select
`LeaderFollowerWeakIT`. For LL, start its profile, use ports 8091–8095 and select
`LeaderlessIT`. Missing node settings, failed dependencies, missing observations
and wrong behaviors fail the tests. Default `mvn verify` compiles these tests
without connecting to a cluster.

`ConsistencyProbe` implements the same assertions for the AWS container runner.
Its JSON lines record the acknowledged tuples, early stale reads, timing and
post-acknowledgement checks. HTTP exchanges and convergence waits are bounded.
The AWS campaign deploys each required configuration on all five hosts before
running the probe on the load host; its dedicated W=1/R=1 fixture is separate
from the 16-row performance matrix. See [AWS campaign](deployment.md#automated-consistency-and-experiment-campaign).

## Component agent checklist

Before implementing, read the matching work package in `docs/agreements.md`, the
shared wire types and `contracts/openapi.yaml`, then this test guide. Implement
component behavior and its unit tests together; do not hand off service code
without meaningful tests of its assignment requirements.

| Component | Minimum unit-test coverage |
| --- | --- |
| Common KV core | Missing keys/empty values; strict protocol validation; atomic per-key version reservation; concurrent get/apply; deterministic tuple maximum; duplicate/out-of-order application; delay injection. |
| Leader–Follower | All three formal R/W cases; leader-only version assignment; per-key increments/order; W=1 returns before remaining propagation; W=5 waits for all replicas; R=3/R=5 select the newest required response; local-only read; missing keys/empty values; delay placement; failed peers return 503. |
| Leaderless | Any node can coordinate; W=5 waits for every replica; reads stay local; deterministic equal-version conflict resolution; old updates cannot overwrite newer tuples; no recursive replication; concurrent writes avoid deadlocks; delays and dependency failures. |
| Load client | Exact requested ratios and deterministic seed; hot-key clustering; LF write/read routing and LL node selection; complete-response timeout; per-request latency/gap fields; stale 404 and version comparisons; atomic acknowledged references; preserved failures and correct summary denominators. |

Name unit classes `*Test.java` or `*Tests.java`, with JUnit 5 test methods. Use the
central `tests/unit/<component>/` source root with normal Java package directories.
Inject mocked peer transports and clocks/barriers as needed. Unit tests must not
require running Docker, AWS, a prestarted five-node cluster, or external peers.
In-process loopback HTTP servers are permitted for transport regression tests.
Keep runtime delays fixed at the specified defaults; test injection is not a
license to remove the assignment's delays from deployed runs.

From the repository root, run the matching fast check:

```sh
mvn -pl shared -am test
mvn -pl services/leader-follower -am test
mvn -pl services/leaderless -am test
mvn -pl clients/load-test -am test
```

Run only the relevant line while developing, then `mvn verify` before handoff.
Inspect Surefire reports in the component's `target/surefire-reports/` and confirm
**its own tests were discovered**, not only the shared scaffold checks. Include
commands, discovered test counts, actual results and remaining limitations in the
PR. Do not disable failing tests or claim unexecuted cluster/AWS checks passed.

The whole-project test campaign separately owns the four cluster consistency
cases below, end-to-end tests, AWS matrix execution, graphs and analysis. Supply
startup/config commands and help debug reported failures. The common KV core/report
part assembles the PDF using supplied figures and interpretation.

## Required consistency tests (PDF pages 4 and 7)

| Case | Setup | Required observations |
| --- | --- | --- |
| LF-1 | W=5, R=1 | Write leader; after 201, leader read returns the new value/version. |
| LF-2 | W=5, R=1 | After write acknowledgement, every follower local read returns the new value/version. |
| LF-3 | W=1, R=1 | After leader acknowledgement, immediate follower local reads during the roughly 1-second window expose a stale value or first-write 404; subsequently all converge. |
| LL-1 | W=5, R=1 | Start a write asynchronously to a seeded/random coordinator. While it is pending, reads at other nodes expose differing/old values. After acknowledgement, coordinator and another node return the written value. |

Use unique keys, isolated writes and controlled barriers/latches around propagation
for deterministic tests. Test the real 200/50 ms configuration as well. Bound all
waits and capture timing/versions; do not make flakiness disappear by sleeping
until after the inconsistency window. Compare an in-flight node value with the
known test write; distinguish this from client stale-after-ack accounting.

Additional component checks: empty values, missing keys, repeated-key increments,
concurrent increments/conflicts, out-of-order replication, idempotent operation IDs,
no recursive fanout, unknown fields and types, missing quorum returning 503, and
thread-safety under concurrent reads/writes. Test no store lock is held over peer
HTTP calls. Do not count local 404s as unavailable peers.

## Required experiment matrix

`experiments/matrix.csv` lists four configurations × four write/read ratios =
**16 runs**. All five nodes and the Java client must run in AWS for final results.
LF W=1/R=1 is an extra consistency fixture and is not one of the four matrix cases.
The assignment specifies no fixed 200000-request requirement for Assignment 4.

For each run: reset all node memory, configure N/R/W and fixed 200 ms writes /
50 ms reads, wait for all five nodes, record exact seed/hot keys/threads and count,
then preserve every request's status, latency, key, version tuple and time gap.
State whether warmup/prepopulation is used and exclude it consistently from
measurements. No automatic retries. Do not mix results from different resets.

Each run needs separate read and write latency distributions, preserving tail
behavior, and a same-key operation-time-gap distribution with population defined.
Produce percentile tables plus ECDF or histogram/CCDF figures that retain long
tails. Include stale-read counts/denominators and per-node distribution. A zero
stale count may be a valid outcome; explain it using the oracle and schedule.

## Handoff and final submission

The source submission includes Java for both databases and the adapted client,
Spring Boot config, Dockerfiles, Terraform, all four consistency tests, and shared
config/protocol files. Ensure teaching staff can read the Khoury repository.

The PDF includes every member's name, repo URL, experiment configuration table,
read/write latency and same-key interval graphs for the four N/R/W cases across
all workload ratios, and reasoned analysis. Explain how the generator clusters
same-key activity and how staleness is defined. Recommend database/configurations
for read-heavy versus write-heavy applications based on actual evidence.

**Walkthrough videos are required**: all members must appear explaining different
parts, including message flows for each N/R/W case, tricky concurrency/version
behavior and error handling. A PDF alone is not the complete submission.

The rubric assigns 40 points to code/config, 10 to walkthrough videos and 50 to
the PDF. The PDF's graph subsection has an arithmetic inconsistency; satisfy all
listed graph categories rather than inferring that one category is optional.
Check Canvas for deadline and submission/video delivery details.

Store local evidence under `tmp/results/RUN_ID/`, containing raw attempts, summary,
configuration/image versions, figures, commands, test logs and interpretation.
Share that ignored folder separately; another clone will not receive it. Keep
credentials/state out of evidence. Record actual AWS shutdown after daily use.

## AWS orchestration checks

`python3 -m unittest discover -s tests/infra -v` checks the Python infrastructure
orchestration offline. These tests are separate from Java component unit tests
and the required distributed-database consistency cases. Run them after changing
AWS scripts, generated node settings or the experiment matrix. They do not create
AWS resources or prove real IAM/SSM/ECR connectivity.

The December 7 report handoff is `tmp/results/report-handoff-20261207/HANDOFF.md`,
with a portable ZIP at `tmp/results/assignment4-report-handoff-20261207.zip`. It
contains the raw data, 17 figures in PNG/PDF, configuration/digests, actual-result
analysis and validation evidence. Offline regeneration reproduced every PNG and
table byte-for-byte. The PDF and walkthrough videos remain submission work.
The assignment PDF does not explicitly require console screenshots.
