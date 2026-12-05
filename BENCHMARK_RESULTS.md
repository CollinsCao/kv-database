# Leader-Follower Benchmark Results

> **Historical branch note — not current project status.** Earlier missing-store,
> scaffold, test-count and integration-blocker statements below describe that
> branch snapshot and may be superseded by merged changes. Current status and
> instructions are in [README](README.md) and [development](docs/development.md).
> Local timings are not AWS experiment evidence.

Date: 2026-12-04
Status: **No valid cluster performance measurements available**

## Why measurements cannot be reported

The five-node Docker cluster could not reach Spring application readiness. All LF containers exited during context initialization because `ScaffoldController` could not obtain a `LeaderFollowerService` bean. The missing dependency is caused by the absence of a concrete shared `LocalStore` implementation and Spring bean.

The load-test module is also still a scaffold:

```text
NOT_IMPLEMENTED: workload generator and CSV/summary outputs are pending.
```

The consistency module contains only `ClusterEndpoints.java`; it has no executable LF consistency `*IT.java` tests.

## No fabricated measurements

The following fields are intentionally left unavailable rather than populated with estimates or mock-test timings:

| Metric | Result |
|---|---|
| Request count | Not available |
| Successful requests | Not available |
| Failed requests | Not available |
| Throughput | Not available |
| Mean latency | Not available |
| Median latency | Not available |
| P95 latency | Not available |
| P99 latency | Not available |
| Consistency observations | Not available |

No unit-test elapsed time is reported as a cluster benchmark. No Docker startup time or Maven build time is reported as request latency or throughput.

## Reproducible verification commands

```sh
export JAVA_HOME='/Users/collinscao/Library/Java/JavaVirtualMachines/ms-17.0.20.1/Contents/Home'
export PATH="$JAVA_HOME/bin:$PATH"

mvn -pl services/leader-follower -am clean test
mvn verify
mvn verify -Pintegration

docker compose --profile leader-follower up --build -d
docker compose --profile leader-follower ps
docker compose --profile leader-follower logs --tail=40 lf1
docker compose --profile leader-follower down --remove-orphans
```

## Required matrix after integration is supplied

The assignment matrix contains 12 LF experiment rows across:

- `W=5, R=1`: 1%, 10%, 50%, 90% writes
- `W=1, R=5`: 1%, 10%, 50%, 90% writes
- `W=3, R=3`: 1%, 10%, 50%, 90% writes

A final benchmark report must preserve per-request status, latency, key, version tuple, timestamp, and stale-read/gap data, with separate read/write distributions and an explicit warmup policy.

## Verification baseline (not performance data)

- 46 LF component tests passed.
- 7 shared component tests passed.
- Full Maven verification passed.
- Integration profile built successfully with 0 cluster tests discovered.

## Limitation

This is an evidence gap, not a passed benchmark. Marking the PR ready or claiming performance/consistency acceptance would require the external shared store, cluster tooling, consistency tests, load client, and measured runs.
