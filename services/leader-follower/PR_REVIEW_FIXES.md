# LF PR Review Fixes

> **Historical branch note — not current project status.** Earlier missing-store,
> scaffold, test-count and integration-blocker statements below describe that
> branch snapshot and may be superseded by merged changes. Current status and
> instructions are in [README](../../README.md) and [development](../../docs/development.md).
> Local timings are not AWS experiment evidence.

## Environment

- Java: Microsoft OpenJDK 17.0.20.1
- Maven: 3.9.14
- Corrected LF parent: `154ac66a4e73f3d6039ce1445a0b0d4d0ba7951a`
- Common KV Core PR: PR #4, `feature/common-kv-core`, commit `d2f03ef8b917443e1ff35ef45604ff68008b56c8`
- Shared PR merge status: open, not merged into main

## Finding 1: Spring bean wiring

### Root cause
`LeaderFollowerService` used `@ConditionalOnBean(LocalStore.class)`. A bean supplied in a later registration phase or from auto-configuration could be evaluated before the store bean was visible, preventing service registration despite a valid store bean.

### Correction
Removed `@ConditionalOnBean(LocalStore.class)`. `LeaderFollowerService` now relies on its constructor-required `LocalStore` dependency, so Spring reports an explicit missing-bean failure and registers the service when the store exists.

### Regression coverage
`SpringWiringTest` verifies:
- a test-only `LocalStore` bean registers `LeaderFollowerService` and `ScaffoldController`;
- required peer, configuration, delay, operation-id, and coordinator dependencies are available;
- controller registration succeeds with the store supplied;
- a missing `LocalStore` produces an explicit `UnsatisfiedDependencyException`.

## Finding 2: complete peer HTTP response deadline

### Root cause
The transport called `HttpClient.send()` with a request timeout. Java 17 request timeouts primarily bound headers, while synchronous future completion may not independently bound consumption of an incomplete response body.

### Correction
Both replication and read paths use `sendAsync()` plus `get(exchangeTimeout, TimeUnit.MILLISECONDS)`. The timeout starts for each entire exchange and covers connection, request, headers, and complete body consumption. Timeout and interruption paths cancel the async exchange and interrupt semantics are preserved. There are no retries and no new executor.

### Regression coverage
The HTTP transport tests cover successful complete exchange, incomplete read and replication bodies, a stalled body, malformed/missing-node read responses, and subsequent same-key-independent progress. Deterministic local fixtures use a 250 ms test deadline and outer assertions.

## Actual verification

- `mvn -pl services/leader-follower -am test`: 52 LF tests passed; 7 shared tests passed.
- `mvn verify`: successful under Java 17.
- `git diff --check`: passed.
- Incomplete/stalled 250 ms cases returned within the independent outer limit.

## Remaining integration dependency

Five-node cluster and official PR #4 integration remain to be performed in an isolated integration worktree. No shared-core implementation was modified or copied into the LF feature branch.
