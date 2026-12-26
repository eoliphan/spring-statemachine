# Failed-Write Veto Investigation and Isolated Replays (#52)

This document records the failed-write veto observations across the ordinary, choice and history transition paths for #52 (under parent #20), along with bounded failing replays for each confirmed fault. All contract cases run against memory, JPA, Redis and MongoDB without changes to the four store adapters, and without asserting a failed veto as correct behavior.

## Scope and target revisions

Keep the unchanged production baseline revision and the test harness revision distinct:

- **Unchanged production baseline revision**: `b7a0354378eec55d218c4d017f7adb9747c38219` (`git diff b7a03543..HEAD -- '*/src/main/*'` is empty; no production code under `src/main` changed).
- **Test harness revision**: `t3/implement-issue-52` (contract cases introduced in `a7cdec90` and refined at `HEAD` of `t3/implement-issue-52`).
- **Contract seam**: `AcquisitionContract` (`spring-statemachine-data/src/testFixtures/java/org/springframework/statemachine/data/AcquisitionContract.java`).
- **Write-failure injection**: `AcquisitionContract.recordWrite(String key, String state)` throws `IllegalStateException` when `state` matches the chosen destination, before any store adapter delegates to its backing repository. None of `MemoryAcquisitionContractTests`, `JpaAcquisitionContractTests`, `RedisAcquisitionContractTests` or `MongoDbAcquisitionContractTests` was modified.
- **Machine definition**: `AcquisitionContract.vetoService()` defines one machine with `stateEntry` actions on `S1`, `S2`, `S3`, `C1`, `C2`, `S21` and `S22` (separate from `initial("S1")` and `initial("S21")` selection):
  - Ordinary path: `S1 --(ordinary)--> S3`
  - Choice path: `S1 --(choose, header route=c1)--> C -> C1` (with `last` target `C2`)
  - History path: `S1 --(open)--> [S2, S22] --(leave)--> S3 --(reenter)--> H2 -> [S2, S22]` (shallow history `H2` under composite state `S2` with initial state `S21`)
- **Out of scope**: Fork branches (sibling ticket), production repairs, multi-record transactions and the publication protocol in #14.

## Observed results across all four stores

Memory (`MemoryAcquisitionContractTests`), JPA (`JpaAcquisitionContractTests`), Redis (`RedisAcquisitionContractTests`) and MongoDB (`MongoDbAcquisitionContractTests`) produced identical observations across all six paths. No adapter-specific differences appeared.

| Path | Target | Interceptions (`preStateChange` attempted / returned) | Attempted / Failed / Delegated writes | Entry effects | `result.getResultType()` & `complete()` | Live configuration | Independent read (`store.read(id)`) | Fresh acquisition | Destination established after veto? |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `ordinary-control` | `S3` | `{S3=1}` / `{S3=1}` | `{S3=1}` / `{}` / `{S3=1}` | `{S3=1}` | `ACCEPTED` / `completed` | `[S3]` | `S3 {}` | `[S3]` | No (control) |
| `ordinary-failed-write` | `S3` | `{S3=1}` / `{}` | `{S3=1}` / `{S3=1}` / `{}` | `{}` | `ACCEPTED` / `completed` | `[S1]` | `S1 {}` | `[S1]` | **No** (veto honored) |
| `choice-control` | `C1` | `{C1=1}` / `{C1=1}` | `{C1=1}` / `{}` / `{C1=1}` | `{C1=1}` | `ACCEPTED` / `completed` | `[C1]` | `C1 {}` | `[C1]` | No (control) |
| `choice-failed-write` | `C1` | `{C1=1}` / `{}` | `{C1=1}` / `{C1=1}` / `{}` | `{C1=1}` | `ACCEPTED` / `completed` | `[C1]` | `S1 {}` | `[S1]` | **Yes (`C1`)** |
| `history-control` | `S22` | `{S22=1}` / `{S22=1}` | `{S21=1, S22=1}` / `{}` / `{S21=1, S22=1}` | `{S2=1, S21=1, S22=1}` | `ACCEPTED` / `completed` | `[S2, S22]` | `S21 {null=S22}` | `[S2, S21]` | No (control; see out-of-scope discovery) |
| `history-failed-write` | `S22` | `{S22=1}` / `{}` | `{S21=1, S22=1}` / `{S22=1}` / `{S21=1}` | `{S2=1, S21=1, S22=1}` | `ACCEPTED` / `completed` | `[S2, S22]` | `S21 {null=S22}` | `[S2, S21]` | **Yes (`S2`, `S21`, `S22`; store overwritten with `S21`)** |

Ordered traces captured on every store:

- `ordinary-control`: `[pre:S3, write-delegated:S3, pre-returned:S3, entry:S3]`
- `ordinary-failed-write`: `[pre:S3, write-failed:S3]`
- `choice-control`: `[pre:C1, write-delegated:C1, pre-returned:C1, entry:C1]`
- `choice-failed-write`: `[pre:C1, write-failed:C1, entry:C1]`
- `history-control`: `[pre:S22, write-delegated:S22, pre-returned:S22, entry:S2, write-delegated:S21, entry:S21, entry:S22]`
- `history-failed-write`: `[pre:S22, write-failed:S22, entry:S2, write-delegated:S21, entry:S21, entry:S22]`

## Destinations established after a veto

1. **Ordinary (`S3`)**: Veto honored. No destination is established after the failed write. Live state, independent read and fresh acquisition all agree on `[S1]`. No entry action runs for `S3`.
2. **Choice (`C1`)**: Veto ignored. `C1` is established in the live machine and `C1`'s entry action executes once, while the store still holds `S1 {}` and fresh acquisition recovers `[S1]`.
3. **History (`S22` via `H2`)**: Veto ignored. The live machine establishes `[S2, S22]` and runs entry actions for `S2`, `S21` and `S22`. Because entering `S2` starts its submachine without disabling initial entry, the child initial transition also delegates a write of `S21 {null=S22}` under the same key `id`, overwriting the durable `S3 {S2=S22}` record. Fresh acquisition then recovers `[S2, S21]`, which matches neither the prior durable state `[S3]` nor the live state `[S2, S22]`.

## Comparison with the reference guide and compatibility impact

The reference guide (`docs/src/reference/asciidoc/sm-persist.adoc`, lines 31-36) states that when a persistence interceptor callback fails during a state change, the state machine can halt the state change attempt instead of ending in an inconsistent state.

In `AbstractStateMachine.switchToState` (`spring-statemachine-core/src/main/java/org/springframework/statemachine/support/AbstractStateMachine.java`, lines 974-1007):

- Line 977 checks `!callPreStateChangeInterceptors(state, message, transition, stateMachine)` and returns `Mono.empty()` for non-initial, non-transient targets (ordinary transitions).
- Commit `bd7e0141` excluded transient pseudostates (`CHOICE`, `HISTORY_SHALLOW`, `HISTORY_DEEP`, etc.) from line 977 to avoid persisting transient pseudostates before resolution.
- Line 987 calls `callPreStateChangeInterceptors(toState, message, transition, stateMachine)` on the resolved target, but discards the returned `boolean` and always continues to `setCurrentState`.

### Compatibility assessment (ADR 0001)

- **Recommended direction**: Repair the resolved-target veto in a separate production-fix ticket by checking the boolean returned at `AbstractStateMachine.java:987` and returning `Mono.empty()` when `false`, matching the ordinary path at line 977.
- **Behavior change for callers**: Existing applications whose `preStateChange` interceptor throws on a resolved choice or history target currently continue into the target state and run its entry actions. After a repair, those transitions will halt at the source state, entry actions will not run and (for history re-entry into composite states) the child submachine will not start or write `S21`.
- **Event result signaling**: On the ordinary path today, a vetoed transition still returns `ResultType.ACCEPTED` and `result.complete()` completes cleanly without an error signal because `callPreStateChangeInterceptors` catches `Exception` and returns `false`. Checking the boolean at line 987 preserves that existing event-result contract; propagating the write failure through `result.complete()` would be a separate, broader breaking change.

## Bounded failing replays for confirmed faults

The committed contract tests in `AcquisitionContract` stay green across all four stores without asserting any failed veto or overwrite as expected behavior.

The three replay methods live in the `t3/implement-issue-52` test harness (first introduced at `a7cdec90` and updated at `HEAD` of `t3/implement-issue-52`) and do not exist in `AcquisitionContract.java` at `b7a03543`. To reproduce against an isolated `b7a03543` production baseline checkout, overlay `AcquisitionContract.java` from the `t3/implement-issue-52` harness first:

```sh
git checkout t3/implement-issue-52 -- spring-statemachine-data/src/testFixtures/java/org/springframework/statemachine/data/AcquisitionContract.java
```

On `t3/implement-issue-52` (`HEAD`) itself, `src/main` is byte-identical to `b7a03543`, so append the replay assertions directly and run the focused store commands.

### Focused replay command (all four stores)

```sh
./gradlew --no-parallel --continue \
  :spring-statemachine-data-common:test --tests '*MemoryAcquisitionContractTests.failedWriteOnChoiceTargetLeavesStoreUnchanged' --tests '*MemoryAcquisitionContractTests.failedWriteOnHistoryTargetInterceptsAndFailsResolvedWrite' --tests '*MemoryAcquisitionContractTests.historyTransitionControlInterceptsAndWritesResolvedTarget' --rerun \
  :spring-statemachine-data-common:spring-statemachine-data-jpa:test --tests '*JpaAcquisitionContractTests.failedWriteOnChoiceTargetLeavesStoreUnchanged' --tests '*JpaAcquisitionContractTests.failedWriteOnHistoryTargetInterceptsAndFailsResolvedWrite' --tests '*JpaAcquisitionContractTests.historyTransitionControlInterceptsAndWritesResolvedTarget' --rerun \
  :spring-statemachine-data-common:spring-statemachine-data-redis:test --tests '*RedisAcquisitionContractTests.failedWriteOnChoiceTargetLeavesStoreUnchanged' --tests '*RedisAcquisitionContractTests.failedWriteOnHistoryTargetInterceptsAndFailsResolvedWrite' --tests '*RedisAcquisitionContractTests.historyTransitionControlInterceptsAndWritesResolvedTarget' --rerun \
  :spring-statemachine-data-common:spring-statemachine-data-mongodb:test --tests '*MongoDbAcquisitionContractTests.failedWriteOnChoiceTargetLeavesStoreUnchanged' --tests '*MongoDbAcquisitionContractTests.failedWriteOnHistoryTargetInterceptsAndFailsResolvedWrite' --tests '*MongoDbAcquisitionContractTests.historyTransitionControlInterceptsAndWritesResolvedTarget' --rerun
```

### Replay 1: Choice resolved target (`C1`) ignores failed-write veto

- **Target test**: `AcquisitionContract.failedWriteOnChoiceTargetLeavesStoreUnchanged`
- **Replay assertions** (append at the end of the method):

```java
assertThat(live).containsExactly("S1");
assertThat(count(entryEffects, "C1")).isZero();
assertThat(live).containsExactlyElementsOf(fresh);
```

- **Observed baseline failure at production baseline `b7a03543` with `t3/implement-issue-52` harness (introduced at `a7cdec90`, refreshed at `HEAD`) on Memory, JPA, Redis and MongoDB** (4 of 4 failed, 0 skipped):
  - `AssertionFailedError`: `Expecting actual: ["C1"] to contain exactly (and in same order): ["S1"]`

### Replay 2: History resolved target (`S22`) ignores failed-write veto

- **Target test**: `AcquisitionContract.failedWriteOnHistoryTargetInterceptsAndFailsResolvedWrite`
- **Replay assertions** (append at the end of the method):

```java
assertThat(live).containsExactly("S3");
assertThat(count(entryEffects, "S2")).isZero();
assertThat(count(entryEffects, "S21")).isZero();
assertThat(count(entryEffects, "S22")).isZero();
assertThat(stored.getState()).isEqualTo("S3");
assertThat(stored.getHistoryStates()).containsExactlyEntriesOf(Map.of("S2", "S22"));
assertThat(fresh).containsExactly("S3");
```

- **Observed baseline failure at production baseline `b7a03543` with `t3/implement-issue-52` harness (introduced at `a7cdec90`, refreshed at `HEAD`) on Memory, JPA, Redis and MongoDB** (4 of 4 failed, 0 skipped):
  - `AssertionFailedError`: `Expecting actual: ["S2", "S22"] to contain exactly (and in same order): ["S3"]`

### Out-of-scope discovery replay: Successful history re-entry overwrites root record with child initial `S21`

- **Target test**: `AcquisitionContract.historyTransitionControlInterceptsAndWritesResolvedTarget`
- **Mechanism**: During `S3 --(reenter)--> H2 -> S22`, root `preStateChange` delegates a write of `S22`. Entering composite state `S2` then starts `S2`'s submachine without disabling its initial transition (`StateMachineState.entry` does not call `setInitialEnabled(false)` for `HISTORY_SHALLOW` or `HISTORY_DEEP`). That child initial transition calls `postStateChange(S21, INITIAL)`, which delegates a write of `S21 {null=S22}` under the shared root key `id` (the child-write publication problem tracked under #14/#15), and then executes `S21`'s `stateEntry` action.
- **Replay assertions** (append at the end of the method):

```java
assertThat(count(entryEffects, "S21")).isZero();
assertThat(stored.getState()).isEqualTo("S22");
assertThat(stored.getHistoryStates()).containsExactlyEntriesOf(Map.of("S2", "S22"));
assertThat(fresh).containsExactlyInAnyOrder("S2", "S22");
```

- **Observed baseline failure at production baseline `b7a03543` with `t3/implement-issue-52` harness (introduced at `a7cdec90`, refreshed at `HEAD`) on Memory, JPA, Redis and MongoDB** (4 of 4 failed, 0 skipped):
  - `AssertionFailedError`: `expected: 0 but was: 1` on `count(entryEffects, "S21")`, with independent read `S21 {null=S22}` and fresh acquisition `[S2, S21]`.

## Portable contract execution and required-cases gate

All six new contract cases are registered in `ci/required-persistence-cases.json` alongside the two existing acquisition cases (32 required executions across memory, JPA, Redis and MongoDB).

Run disposable Redis and MongoDB containers (bind MongoDB to `127.0.0.1:27017` on macOS so `EnabledOnMongoDbCondition`'s localhost `ServerSocket` check detects port 27017 in use) and execute:

```sh
STARTED_AT=$(python3 -c 'from datetime import datetime, timezone; print(datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%f")[:-3] + "Z")')
./gradlew --no-parallel --continue \
  :spring-statemachine-data-common:test --tests '*AcquisitionContractTests' --rerun \
  :spring-statemachine-data-common:spring-statemachine-data-jpa:test --tests '*AcquisitionContractTests' --rerun \
  :spring-statemachine-data-common:spring-statemachine-data-redis:test --tests '*AcquisitionContractTests' --rerun \
  :spring-statemachine-data-common:spring-statemachine-data-mongodb:test --tests '*AcquisitionContractTests' --rerun
python3 ci/verify-required-cases.py \
  --required ci/required-persistence-cases.json \
  --reports-dir . \
  --not-before "$STARTED_AT"
```
