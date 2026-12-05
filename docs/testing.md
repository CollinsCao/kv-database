# Tests, experiments and submission evidence

## Existing checks versus pending work

`mvn verify` builds the five-module reactor and runs the shared-core, LF,
LL and load-client unit suites. All four implementations are merged. The root
[README](../README.md#current-status) records current execution status.

The cluster-test module currently contains an address helper, not executable
whole-cluster consistency tests. Real AWS experiments and graphs remain pending.
Unit tests passing does not prove the four distributed consistency cases or AWS
performance requirements have been satisfied.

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
The `ClusterEndpoints` address helper is available; no tests are falsely skipped.

After implementations and cluster tests exist, start the appropriate profile and:

```sh
LF_NODE_URLS=http://localhost:8081,http://localhost:8082,http://localhost:8083,http://localhost:8084,http://localhost:8085 \
LL_NODE_URLS=http://localhost:8091,http://localhost:8092,http://localhost:8093,http://localhost:8094,http://localhost:8095 \
mvn verify -Pintegration
```

Tests must start/configure their required modes or fail clearly when the supplied
cluster has the wrong R/W. Do not silently test W=5 when the test requires W=1.
The profile currently has no `*IT` implementations; a zero-test success is not
assignment evidence. Default builds must never connect to AWS or a cluster.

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
