# Leader-Follower Integration Report

> **Historical branch note — not current project status.** Earlier missing-store,
> scaffold, test-count and integration-blocker statements below describe that
> branch snapshot and may be superseded by merged changes. Current status and
> instructions are in [README](README.md) and [development](docs/development.md).
> Local timings are not AWS experiment evidence.

Date: 2026-12-04
Branch: `feature/collins-leader-follower`
Verified commit: `74f682e`
Java: Microsoft OpenJDK `17.0.20.1+1-LTS`

## 1. Remote and shared-core reconciliation

`git fetch --prune origin` completed. No fetched branch or `origin/main` update provided a concrete shared `LocalStore` implementation or Spring bean.

The shared module exposes:

- `LocalStore` interface only
- `VersionedValue`, `ProtocolJson`, `WriteRequest`, and `KeyValueService`
- no concrete in-memory store implementation
- no `@Bean`, `@Component`, or `@Configuration` declaring `LocalStore`

## 2. Spring dependency injection verification

The LF service is annotated `@Service` and additionally `@ConditionalOnBean(LocalStore.class)`. `ScaffoldController` constructor-injects `LeaderFollowerService`.

Actual Docker startup log from `lf1`:

```text
UnsatisfiedDependencyException: Error creating bean with name 'scaffoldController'
Parameter 0 of constructor in ScaffoldController required a bean of type
'com.cs6650.lf.LeaderFollowerService' that could not be found
```

All five LF containers exited during Spring context initialization. No `/health` endpoint was reachable.

## 3. Quorum configuration attempts

No configuration run succeeded because the cluster did not start. Feasible unit/component coverage remains separate:

- 46 LF tests passing
- 7 shared tests passing
- 0 LF or shared failures

The following configurations were requested but not executed in a real cluster:

- `W=5, R=1`
- `W=1, R=5`
- `W=3, R=3`
- `W=1, R=1`

## 4. Reproduction commands

```sh
cd '/Users/collinscao/Documents/D System/Assignment/assignment4/cs6650-assignment4'
export JAVA_HOME='/Users/collinscao/Library/Java/JavaVirtualMachines/ms-17.0.20.1/Contents/Home'
export PATH="$JAVA_HOME/bin:$PATH"

mvn -pl services/leader-follower -am clean test
mvn verify
mvn verify -Pintegration

docker compose --profile leader-follower down --remove-orphans
docker compose --profile leader-follower up --build -d
docker compose --profile leader-follower ps
docker compose --profile leader-follower logs --tail=40 lf1

for p in 8081 8082 8083 8084 8085; do
  curl -sS -m 3 "http://127.0.0.1:$p/health"
done

docker compose --profile leader-follower down --remove-orphans
```

## 5. Compatibility assessment

LF-owned compatibility is covered in deterministic tests:

- version reservation and same-key lanes
- `VersionedValue.ORDER` tuple ordering
- atomic replica application delegated to `LocalStore`
- thread-safe coordination outside HTTP/storage delay calls
- artificial write delay owned by LF service/replica path
- artificial read delay owned by LF local/forwarded-read paths

Production compatibility remains unverified because no shared concrete store exists.

## 6. Remaining blockers

1. Team-owned shared core must provide and wire a thread-safe concrete `LocalStore`.
2. Team-owned consistency tests must implement the real LF-1, LF-2, LF-3 cases.
3. Team-owned load client must implement workload generation and raw latency accounting.
4. Team-owned AWS/local environment must execute the matrix and collect evidence.

No AWS resources or paid services were created.

## 7. Acceptance status

**NOT READY for end-to-end or performance acceptance.** The LF implementation passes component verification, but required cluster evidence is blocked by external shared-core and testing-tool dependencies.
