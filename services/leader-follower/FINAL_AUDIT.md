# Independent Leader-Follower Final Audit

> **Historical branch note — not current project status.** Earlier missing-store,
> scaffold, test-count and integration-blocker statements below describe that
> branch snapshot and may be superseded by merged changes. Current status and
> instructions are in [README](../../README.md) and [development](../../docs/development.md).
> Local timings are not AWS experiment evidence.

## Executive summary

Independent review found and corrected three confirmed implementation defects:

1. Same-key reservation/enqueue coordination used an unbounded `ConcurrentHashMap`; it was replaced by bounded 64-stripe locks.
2. The coordinator could leave acknowledgment futures unresolved after executor rejection or shutdown.
3. Follower and leader topology role validation was incomplete; it now enforces `n1=leader`, `n2-n5=follower`.

Additional peer-response validation now requires `node_id` and validates requested-key identity. Regression tests cover topology, shutdown/rejection, concurrent same-key writes, and invalid peer data.

Actual verification: Java 17.0.20.1; LF clean test 46 tests; shared 7 tests; `mvn verify` successful.

## Requirement traceability matrix

| Requirement | Source | Implementation | Test | Result |
|---|---|---|---|---|
| N=5 node topology | agreements/development | `LfConfiguration` | `LfConfigurationTest` | PASS |
| W=5/R=1 | agreements | `LeaderFollowerService.executeWrite/read` | write/read tests | PASS |
| W=1/R=5 | agreements | fixed W=1 and R=5 branches | write/read tests | PASS |
| W=3/R=3 | agreements | fixed first-two followers | write/read tests | PASS |
| W=1/R=1 fixture | agreements/testing | supported configuration | configuration tests | PASS |
| Leader-only writes | agreements/OpenAPI | role check + reservation | local operations test | PASS |
| Sequential follower writes | agreements | ordered for-loops | write tests | PASS |
| W=1 leader then background | agreements | apply leader, ack, propagate remaining | W=1 test | PASS |
| W=3 prefix then leader then background | agreements | followers 1-2, leader, ack, followers 3-4 | W=3 test | PASS |
| W=5 all followers then leader | agreements | four-follower loop, then leader | W=5 test | PASS |
| Fixed-prefix quorum | team agreement | required-position success checks | required failure test | PASS |
| R=1 addressed node only | agreements | `localRead` | R=1 test | PASS |
| R=3 three ordered followers, leader excluded | agreements | first three follower URLs | R=3 test | PASS |
| R=5 leader plus all followers | agreements | store plus four local reads | R=5 test | PASS |
| Follower public read forwarding R>1 | agreements | publicRead to leader | forwarding test | PASS |
| Local 404 absence | agreements | Optional.empty | transport/local tests | PASS |
| Empty string values | shared/Wire contract | preserved by protocol types | controller/local tests | PASS |
| Replica no reservation/fanout | agreements/OpenAPI | applyReplica only | replica test | PASS |
| 200 ms write action | agreements | delay before leader/replica store action | delay mocks | PASS |
| 50 ms addressed read | agreements | delay in localRead/public leader/follower branches | delay mocks | PASS |
| Strict JSON | ProtocolJson | shared mapper bean/converter | controller tests | PASS |
| Invalid peer response | protocol review | IOException plus node/key validation | HTTP transport tests | PASS |

## Confirmed defects and corrective changes

### 1. Unbounded same-key lock map

- Defect: `ConcurrentHashMap<String,Object>` created an unbounded lock entry for every key.
- Fix: 64 bounded lock stripes selected by stable key hash.
- Same-key writes still reserve and enqueue under the same stripe lock; HTTP waits occur outside it.

### 2. Executor rejection/shutdown unresolved acknowledgment

- Defect: shutdown or a dependent-future rejection could leave acknowledgment unresolved.
- Fix: immediate shutdown rejection handling plus dependent-future error callback terminally completing acknowledgments.
- Regression: `rejectedSubmissionHasTerminalFutures`.

### 3. Topology role ambiguity

- Defect: configuration allowed arbitrary n1-n5 IDs for either role despite Compose topology.
- Fix: enforce leader `n1`, follower `n2-n5`.
- Regression: `LfConfigurationTest.leaderAndFollowerNodeRolesAreMappedToTopology`.

## Concurrency review

- Same-key reservation and lane submission are serialized under bounded stripes.
- Lane tails serialize same-key tasks.
- Different-key tasks use independent lane chains on a shared pool.
- 8 workers and 64 queued tasks are bounded.
- Lane map and cleanup use the lane-map lock.
- No `LocalStore` lock is held across HTTP/delay calls.
- Required follower failures do not stop later required or remaining sends.
- Ack and completion futures are terminal on success, dependency failure, and shutdown/rejection.
- One remaining concern: `close()` waits up to 30 seconds for running peer requests while HTTP itself has a 5-second bound, so accepted work should terminate within bounded transport time.

## Protocol review

- Endpoints and methods match OpenAPI.
- Strict mapper rejects unknown fields and scalar coercion.
- 404 is handled as absence for peer reads.
- 503 is used for dependency/quorum failures.
- 409 is used for follower writes.
- Peer replies require key consistency, tuple metadata, and `node_id`.
- HTTP transport uses 2-second connect and 5-second request timeouts.

## Delay review

- Local read: one 50 ms delay.
- Public R=1: delegates once to localRead.
- Follower R>1: one forwarding 50 ms delay; leader public read adds orchestration/read delay once.
- R=3/R=5 leader peer local-read endpoints each apply their own 50 ms delay.
- Leader/replica storage action: one 200 ms write delay.
- No storage implementation sleep exists in the LF-owned code.
- Double-delay risk remains only if shared core later adds embedded sleep; team integration must keep shared storage sleep-free.

## Test quality

The suite is now 46 LF tests. Tests cover configuration, strict HTTP, local operations, write/read quorums, forwarding, peer failure, lane serialization, independent keys, shutdown/rejection, and peer response validation. Mocked tests verify orchestration, not cluster correctness.

## Maven verification

- Java: 17.0.20.1
- Maven: 3.9.14
- Clean LF reactor test: 46 LF, 7 shared, 0 failures.
- `mvn verify`: successful.
- `git diff --check`: clean.

## 2026-12-04 verification update

### Remote/shared-core check

- `git fetch --prune origin` completed.
- `origin/main` and fetched branches did not add a concrete shared `LocalStore` implementation or Spring bean.
- The shared source set contains an interface only.

### Maven verification

- Java: Microsoft OpenJDK `17.0.20.1+1-LTS`.
- Clean LF reactor: 46 LF tests + 7 shared tests, 0 failures.
- Full `mvn verify`: success.
- `mvn verify -Pintegration`: success as a build, but 0 integration tests were discovered.
- `git diff --check`: clean.

### Real Docker startup

- Docker daemon: available.
- Five-node LF image build: success.
- Container startup: all containers started, then exited with Spring startup failure.
- Exact observed defect: `ScaffoldController` had no qualifying `LeaderFollowerService` bean because the shared concrete `LocalStore`/bean was absent.
- No five-node HTTP endpoint became reachable; therefore no real quorum, consistency, delay, or throughput measurements were obtained.

### Testing-tool availability

- `tests/consistency` contains `ClusterEndpoints.java` only; required LF-1, LF-2, LF-3 and LL-1 `*IT.java` cases are absent.
- `clients/load-test` is a scaffold printing `NOT_IMPLEMENTED`; it cannot generate the 16-run matrix or raw metrics.

### Updated classification

LF-owned implementation and component verification are complete. Shared-core integration and team-owned end-to-end/performance tooling remain genuine external blockers. The PR remains draft and is not ready to be marked ready for review until cluster evidence is supplied.

## Shared-core integration blocker

No concrete `LocalStore` implementation or Spring bean exists in `shared/`.

Required integration:

- Implement/obtain `LocalStore`.
- Register a per-node Spring `@Bean` or component.
- Inject `LeaderFollowerService` constructor dependencies.
- Implement reservation atomically and monotonically per key.
- Implement `applyIfNewer` atomically with `VersionedValue.ORDER`.
- Keep storage free of artificial sleeps.
- Preserve 200/50 delay ownership in LF orchestration.
- Ensure `reserveNextVersion` overflow behavior does not wrap.

## Team integration checklist

- [ ] Shared core adds concrete thread-safe `LocalStore`.
- [ ] Shared core registers the bean for the Spring context.
- [ ] LF service starts with real store.
- [ ] Leader reserve 1 and repeated increments verify.
- [ ] Replica application does not reserve versions.
- [ ] Out-of-order and duplicate values do not regress.
- [ ] Shared/core delays remain absent.
- [ ] Docker Compose five-node startup succeeds.
- [ ] HTTP W/R consistency cases pass.

## Cluster reproduction commands

```sh
cp .env.example .env
docker compose --profile leader-follower up --build -d
curl -f http://localhost:8081/health
curl -f http://localhost:8082/health
curl -f http://localhost:8083/health
curl -f http://localhost:8084/health
curl -f http://localhost:8085/health

curl -i -X PUT http://localhost:8081/kv -H 'Content-Type: application/json' -d '{"key":"audit-1","value":"v1"}'
curl -i 'http://localhost:8081/local_read?key=audit-1'
curl -i 'http://localhost:8082/local_read?key=audit-1'

docker compose --profile leader-follower logs --tail=100
docker compose --profile leader-follower down
```

These commands were not claimed as executed because the production shared store bean is unavailable.

## Pull Request title

`feat(lf): complete leader-follower implementation and independent audit fixes`

## Pull Request description

Complete the Leader-Follower HTTP API, local operations, write/read quorum orchestration, bounded ordered replication, peer transport, configuration validation, and component test coverage. Independent audit fixes include bounded per-key lock stripes, terminal future handling for executor shutdown/rejection, topology role validation, and peer response key/node validation. Shared concrete `LocalStore` integration remains a documented external blocker.

## Final classification

**IMPLEMENTATION COMPLETE — INTEGRATION BLOCKED**
