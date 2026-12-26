# Complete Snapshot Rollback Verification and Isolated Replays (#54)

This document records the complete snapshot rollback results for #54 (under parent #21) across core persister tests and all four stores (memory, JPA, Redis and MongoDB), together with bounded failing replays for each confirmed discrepancy. The ordinary test suite stays green without asserting leaked history or key overwrites as expected behavior.

## Scope and target revisions

Keep the unchanged production baseline revision and the test harness revision distinct:

- **Unchanged production baseline revision**: `e8ef0762eac29cd4eabd7891a9d5ba7db4b923c9` (`git diff e8ef0762..HEAD -- '*/src/main/*'` is empty; no production code under `src/main` changed).
- **Test harness branch**: `t3/implement-issue-54-1`.
- **Core seam**: `StateMachinePersister.restore` in `CompleteSnapshotRollbackTests` (`spring-statemachine-core/src/test/java/org/springframework/statemachine/persist/CompleteSnapshotRollbackTests.java`).
- **Store seam**: `DefaultStateMachineService` and `StateMachineRuntimePersister` in `AcquisitionContract` (`spring-statemachine-data/src/testFixtures/java/org/springframework/statemachine/data/AcquisitionContract.java`), exercised by `MemoryAcquisitionContractTests`, `JpaAcquisitionContractTests`, `RedisAcquisitionContractTests` and `MongoDbAcquisitionContractTests`.
- **Observation rule**: Every test observes history by entering through history states (`H2`, `H23`) and checking active leaves, inactive grandchildren, the next event and `stateEntry` action counts. No test reads the live machine's internal history field.
- **Fixture scope declarations**: Every fixture declares `COMPLETE_SNAPSHOT` and names its logical machine (`order-1001` in core tests; generated UUID `id` in store tests). Scope is never inferred from an empty history map alone.
- **Out of scope**: Partial updates and order isolation (sibling ticket), a new format, identity metadata, migration design (#18) and production repairs (tracked in separate tickets).

## Core persister results (`StateMachinePersister.restore`)

All four core fixtures compare a fresh machine against a reused machine that visited `S232` (populating inactive nested branch `H23 -> S232`), then `S22` (populating `H2 -> S22`), then left `S2` to `S3` before restoring the older complete snapshot at `S1`.

| Test case | Declared fixture scope | Target | Active after restore (restore actions) | History re-entry active leaves (entry actions) | Next event active leaves (entry actions) | Matches contract? |
| --- | --- | --- | --- | --- | --- | --- |
| `rollbackUnsetHistoryIntoFreshAndReusedMachines` (`H2`) | `COMPLETE_SNAPSHOT`, `order-1001`, unset `H2`/`H23` | Fresh | `[S1]` (`{}`) | `[S2, S21]` (`{S2=1, S21=1}`) | `[S2, S21_DONE]` (`{S21_DONE=1}`) | Yes |
| `rollbackUnsetHistoryIntoFreshAndReusedMachines` (`H2`) | `COMPLETE_SNAPSHOT`, `order-1001`, unset `H2`/`H23` | Reused | `[S1]` (`{}`) | `[S2, S22]` (`{S2=1, S21=1, S22=1}`) | `[S2, S22_DONE]` (`{S22_DONE=1}`) | **No** (Discrepancy 1) |
| `rollbackUnsetHistoryIntoFreshAndReusedMachines` (`H23`) | `COMPLETE_SNAPSHOT`, `order-1001`, unset `H2`/`H23` | Fresh | `[S1]` (`{}`) | `[S2, S23, S231]` (`{S23=1, S231=1}`) | `[S2, S23, S231_DONE]` (`{S231_DONE=1}`) | Yes |
| `rollbackUnsetHistoryIntoFreshAndReusedMachines` (`H23`) | `COMPLETE_SNAPSHOT`, `order-1001`, unset `H2`/`H23` | Reused | `[S1]` (`{}`) | `[S2, S23, S232]` (`{S23=1, S231=1, S232=1}`) | `[S2, S23, S232_DONE]` (`{S232_DONE=1}`) | **No** (Discrepancy 2) |
| `rollbackUnsetHistoryWithDefaultTransitionIntoFreshAndReusedMachines` | `COMPLETE_SNAPSHOT`, `order-1001`, unset `H2`, default `S2_DEFAULT` | Fresh | `[S1]` (`{}`) | `[S2, S2_DEFAULT]` (`{S2=1, S21=1, S2_DEFAULT=1}`) | `[S2, S2_DEFAULT_DONE]` (`{S2_DEFAULT_DONE=1}`) | Yes (see out-of-scope note on `S21` entry) |
| `rollbackUnsetHistoryWithDefaultTransitionIntoFreshAndReusedMachines` | `COMPLETE_SNAPSHOT`, `order-1001`, unset `H2`, default `S2_DEFAULT` | Reused | `[S1]` (`{}`) | `[S2, S22]` (`{S2=1, S21=1, S22=1}`) | `[S2, S22_DONE]` (`{S22_DONE=1}`) | **No** (Discrepancy 3) |
| `rollbackUnsetDeepHistoryIntoFreshAndReusedMachines` | `COMPLETE_SNAPSHOT`, `order-1001`, unset deep `H2` | Fresh | `[S1]` (`{}`) | `[S2, S21]` (`{S2=1, S21=1}`) | `[S2, S21_DONE]` (`{S21_DONE=1}`) | Yes |
| `rollbackUnsetDeepHistoryIntoFreshAndReusedMachines` | `COMPLETE_SNAPSHOT`, `order-1001`, unset deep `H2` | Reused | `[S1]` (`{}`) | `[S2, S23, S232]` (`{S2=1, S21=1, S23=1, S231=1, S232=1}`) | `[S2, S23, S232_DONE]` (`{S232_DONE=1}`) | **No** (Discrepancy 4) |
| `rollbackEarlierPopulatedHistoryReplacesDirectHistoryOnReusedMachine` (`H2`) | `COMPLETE_SNAPSHOT`, `order-1001`, `H2=S2A`, unset `H23` | Fresh / Reused | `[S1]` (`{}`) | `[S2, S2A]` (`{S2=1, S21=1, S2A=1}`) | `[S2, S2A_DONE]` (`{S2A_DONE=1}`) | Yes (direct populated `H2` replaced) |
| `rollbackEarlierPopulatedHistoryReplacesDirectHistoryOnReusedMachine` (`H23`) | `COMPLETE_SNAPSHOT`, `order-1001`, `H2=S2A`, unset `H23` | Fresh | `[S1]` (`{}`) | `[S2, S23, S231]` (`{S23=1, S231=1}`) | `[S2, S23, S231_DONE]` (`{S231_DONE=1}`) | Yes |
| `rollbackEarlierPopulatedHistoryReplacesDirectHistoryOnReusedMachine` (`H23`) | `COMPLETE_SNAPSHOT`, `order-1001`, `H2=S2A`, unset `H23` | Reused | `[S1]` (`{}`) | `[S2, S23, S232]` (`{S23=1, S231=1, S232=1}`) | `[S2, S23, S232_DONE]` (`{S232_DONE=1}`) | **No** (Discrepancy 2 persists even when `H2` is overwritten) |

## Four-store portable rollback results (`AcquisitionContract`)

### In-place rollback (`completeSnapshotRollbackAcrossFreshAcquisitionAndReusedMachine`)

Memory, JPA, Redis and MongoDB produced identical behavioral outcomes for in-place rollback under key `id` (`COMPLETE_SNAPSHOT`, logical machine `id`, `state=S1`, `history={}`):

| Store | Actual key pattern after rollback | Independent read before / after rollback | Fresh acquisition (`acquireStateMachine(id)`) | Reused machine (`persister.restore(reused, id)`) |
| --- | --- | --- | --- | --- |
| Memory | `memory:<id>(machineId=<id>,state=S1)` | `<id> S3 {S2=S22}` / `<id> S1 {}` | `[S1]` (`{}` actions, `{}` writes); `H2` -> `[S2, S21]` -> `[S2, S21_DONE]`; `H23` -> `[S2, S23, S231]` -> `[S2, S23, S231_DONE]` | `[S1]` (`{}` actions); `H2` -> `[S2, S22]` -> `[S2, S22_DONE]`; `H23` -> `[S2, S23, S232]` -> `[S2, S23, S232_DONE]` |
| JPA | `state_machine.machine_id=<id>(state=S1)` | `<id> S3 {S2=S22}` / `<id> S1 {}` | Identical to Memory | Identical to Memory |
| Redis | `RedisRepositoryStateMachine:<id>(exists=true,id=<id>,machineId=<id>,state=S1)` | `<id> S3 {S2=S22}` / `<id> S1 {}` | Identical to Memory | Identical to Memory |
| MongoDB | `MongoDbRepositoryStateMachine._id=<id>(machineId=<id>,state=S1)` | `<id> S3 {S2=S22}` / `<id> S1 {}` | Identical to Memory | Identical to Memory |

### Separate checkpoint key (`rollbackCheckpointUnderSeparateKeyRecordsStoreKeyHandling`)

Writing the older complete snapshot (`context.getId() == id`, `state=S1`, `history={}`) under separate key `other` exposes a key-handling discrepancy in JPA:

| Store | Actual stored keys after `store.write(olderSnapshot, other)` | Independent read `store.read(id)` | Independent read `store.read(other)` | Fresh acquisition of `id` |
| --- | --- | --- | --- | --- |
| Memory | `memory:<id>(machineId=<id>,state=S3)`, `memory:<other>(machineId=<id>,state=S1)` | `<id> S3 {S2=S22}` | `<id> S1 {}` | `[S3]` |
| JPA | `state_machine.machine_id=<id>(state=S1)` (only one row; `other` absent) | `<id> S1 {}` (**overwritten**) | `null` (**missing**) | `[S1]` (**overwritten**) |
| Redis | `RedisRepositoryStateMachine:<id>(exists=true,id=<id>,machineId=<id>,state=S3)`, `RedisRepositoryStateMachine:<other>(exists=true,id=<other>,machineId=<id>,state=S1)` | `<id> S3 {S2=S22}` | `<id> S1 {}` | `[S3]` |
| MongoDB | `MongoDbRepositoryStateMachine._id=<id>(machineId=<id>,state=S3)`, `MongoDbRepositoryStateMachine._id=<other>(machineId=<id>,state=S1)` | `<id> S3 {S2=S22}` | `<id> S1 {}` | `[S3]` |

## Root causes of confirmed discrepancies

1. **Direct unset history retained on reused machine (`AbstractStateMachine.java:837-886`)**: `resetStateMachineReactively` resolves the history target from `stateMachineContext.getHistoryStates()` and calls `setState(h)` only when `h != null`. When a complete snapshot omits a history owner (`h == null`), the existing `HistoryPseudoState` retains the later run's remembered state (`S22` for shallow `H2`, bypassing default transition `S2_DEFAULT`, and `S232` for deep `H2`).
2. **Inactive nested branch grandchild history retained on reused machine (`AbstractStateMachine.java:859-880`)**: `resetStateMachineReactively` visits only direct `s.isSubmachineState()` children of the current machine and never recurses into nested submachines of inactive composite states. Even when direct history `H2` is overwritten (`S22 -> S2A`), grandchild history `H23` retains `S232`.
3. **JPA write ignores `contextObj` (`JpaRepositoryStateMachinePersist.java:81-87`)**: `JpaRepositoryStateMachinePersist.build` sets `@Id machineId = context.getId()` and ignores `contextObj`, whereas `RepositoryStateMachinePersist.read` queries `findById(contextObj.toString())`. `RedisRepositoryStateMachinePersist` and `MongoDbRepositoryStateMachinePersist` store `id = contextObj.toString()` separately from `machineId = context.getId()`. Writing a snapshot whose `context.getId()` differs from `contextObj` therefore overwrites row `context.getId()` in JPA and leaves `contextObj` unreadable.

## Out-of-scope discoveries observed during verification

- **Unset child history NPE in runtime persister (#7 / #15)**: Entering `S2` (with unset `H2`) or `S23` (with unset `H23`) during fresh-acquisition re-entry triggers `AbstractPersistingStateMachineInterceptor.postStateChange` -> `buildStateMachineContext` line 190 (`NullPointerException` on `HistoryPseudoState.getState().getId()`). `AbstractStateMachine` catches and logs the warning while establishing `[S2, S21]` and `[S2, S23, S231]` in memory.
- **Extra initial-state entry action on non-initial history targets (`StateMachineState.java:183-219`)**: Re-entering a composite state via history when the target is not the initial substate (`S22`, `S2_DEFAULT`, `S2A` in `S2`; `S232` in `S23`) starts the submachine without disabling its initial transition, firing `S21` (or `S231`) entry actions in addition to the resolved history target's entry action.

## Bounded failing replays (kept out of the ordinary suite)

Each replay below was executed against unchanged production baseline `e8ef0762eac29cd4eabd7891a9d5ba7db4b923c9` with the `t3/implement-issue-54-1` test harness and zero skips.

### Focused replay command

```sh
./gradlew --no-parallel --continue \
  :spring-statemachine-core:test --tests '*CompleteSnapshotRollbackTests' --rerun \
  :spring-statemachine-data-common:test --tests '*MemoryAcquisitionContractTests.completeSnapshotRollbackAcrossFreshAcquisitionAndReusedMachine' --tests '*MemoryAcquisitionContractTests.rollbackCheckpointUnderSeparateKeyRecordsStoreKeyHandling' --rerun \
  :spring-statemachine-data-common:spring-statemachine-data-jpa:test --tests '*JpaAcquisitionContractTests.completeSnapshotRollbackAcrossFreshAcquisitionAndReusedMachine' --tests '*JpaAcquisitionContractTests.rollbackCheckpointUnderSeparateKeyRecordsStoreKeyHandling' --rerun \
  :spring-statemachine-data-common:spring-statemachine-data-redis:test --tests '*RedisAcquisitionContractTests.completeSnapshotRollbackAcrossFreshAcquisitionAndReusedMachine' --tests '*RedisAcquisitionContractTests.rollbackCheckpointUnderSeparateKeyRecordsStoreKeyHandling' --rerun \
  :spring-statemachine-data-common:spring-statemachine-data-mongodb:test --tests '*MongoDbAcquisitionContractTests.completeSnapshotRollbackAcrossFreshAcquisitionAndReusedMachine' --tests '*MongoDbAcquisitionContractTests.rollbackCheckpointUnderSeparateKeyRecordsStoreKeyHandling' --rerun
```

### Replay 1: Unset shallow `H2` and inactive grandchild `H23` on reused machine

- **Target test**: `CompleteSnapshotRollbackTests.rollbackUnsetHistoryIntoFreshAndReusedMachines`
- **Replay assertions** (append before `finally`):

```java
assertThat(reusedH2.activeAfterReenter()).containsExactlyInAnyOrderElementsOf(freshH2.activeAfterReenter());
assertThat(reusedH2.reenterActionCounts()).isEqualTo(freshH2.reenterActionCounts());
assertThat(reusedH2.activeAfterNextEvent()).containsExactlyInAnyOrderElementsOf(freshH2.activeAfterNextEvent());
assertThat(reusedH2.nextEventActionCounts()).isEqualTo(freshH2.nextEventActionCounts());
assertThat(reusedH23.activeAfterReenter()).containsExactlyInAnyOrderElementsOf(freshH23.activeAfterReenter());
assertThat(reusedH23.reenterActionCounts()).isEqualTo(freshH23.reenterActionCounts());
assertThat(reusedH23.activeAfterNextEvent()).containsExactlyInAnyOrderElementsOf(freshH23.activeAfterNextEvent());
assertThat(reusedH23.nextEventActionCounts()).isEqualTo(freshH23.nextEventActionCounts());
```

- **Observed failure at `e8ef0762`**: `AssertionError: Expecting actual: ["S2", "S22"] to contain exactly in any order: ["S2", "S21"]` (and on `reusedH23` independently: `["S2", "S23", "S232"]` vs `["S2", "S23", "S231"]`).

### Replay 2: Default history transition bypassed on reused machine

- **Target test**: `CompleteSnapshotRollbackTests.rollbackUnsetHistoryWithDefaultTransitionIntoFreshAndReusedMachines`
- **Replay assertions** (append before `finally`):

```java
assertThat(reusedProbe.activeAfterReenter()).containsExactlyInAnyOrderElementsOf(freshProbe.activeAfterReenter());
assertThat(reusedProbe.activeAfterNextEvent()).containsExactlyInAnyOrderElementsOf(freshProbe.activeAfterNextEvent());
assertThat(reusedProbe.nextEventActionCounts()).isEqualTo(freshProbe.nextEventActionCounts());
```

- **Observed failure at `e8ef0762`**: `AssertionError: Expecting actual: ["S2", "S22"] to contain exactly in any order: ["S2", "S2_DEFAULT"]`.

### Replay 3: Unset deep history retains later grandchild `S232` on reused machine

- **Target test**: `CompleteSnapshotRollbackTests.rollbackUnsetDeepHistoryIntoFreshAndReusedMachines`
- **Replay assertions** (append before `finally`):

```java
assertThat(reusedProbe.activeAfterReenter()).containsExactlyInAnyOrderElementsOf(freshProbe.activeAfterReenter());
assertThat(reusedProbe.reenterActionCounts()).isEqualTo(freshProbe.reenterActionCounts());
assertThat(reusedProbe.activeAfterNextEvent()).containsExactlyInAnyOrderElementsOf(freshProbe.activeAfterNextEvent());
assertThat(reusedProbe.nextEventActionCounts()).isEqualTo(freshProbe.nextEventActionCounts());
```

- **Observed failure at `e8ef0762`**: `AssertionError: Expecting actual: ["S2", "S23", "S232"] to contain exactly in any order: ["S2", "S21"]`.

### Replay 4: Inactive grandchild `H23` leaks `S232` even when direct `H2` is overwritten

- **Target test**: `CompleteSnapshotRollbackTests.rollbackEarlierPopulatedHistoryReplacesDirectHistoryOnReusedMachine`
- **Replay assertions** (append before `finally`):

```java
assertThat(reusedH23Probe.activeAfterReenter()).containsExactlyInAnyOrderElementsOf(freshH23Probe.activeAfterReenter());
assertThat(reusedH23Probe.reenterActionCounts()).isEqualTo(freshH23Probe.reenterActionCounts());
assertThat(reusedH23Probe.activeAfterNextEvent()).containsExactlyInAnyOrderElementsOf(freshH23Probe.activeAfterNextEvent());
assertThat(reusedH23Probe.nextEventActionCounts()).isEqualTo(freshH23Probe.nextEventActionCounts());
```

- **Observed failure at `e8ef0762`**: `AssertionError: Expecting actual: ["S2", "S23", "S232"] to contain exactly in any order: ["S2", "S23", "S231"]`.

### Replay 5: Reused machine rollback diverges from fresh acquisition across all four stores

- **Target test**: `AcquisitionContract.completeSnapshotRollbackAcrossFreshAcquisitionAndReusedMachine`
- **Replay assertions** (append at end of method):

```java
assertThat(reusedActiveAfterH2).containsExactlyInAnyOrderElementsOf(freshActiveAfterH2);
assertThat(reusedH2Actions).isEqualTo(freshH2Actions);
assertThat(reusedActiveAfterNext).containsExactlyInAnyOrderElementsOf(freshActiveAfterNext);
assertThat(reusedNextActions).isEqualTo(freshNextActions);
assertThat(reusedActiveAfterH23).containsExactlyInAnyOrderElementsOf(freshActiveAfterH23);
assertThat(reusedH23Actions).isEqualTo(freshH23Actions);
assertThat(reusedActiveAfterNextBranch).containsExactlyInAnyOrderElementsOf(freshActiveAfterNextBranch);
assertThat(reusedNextBranchActions).isEqualTo(freshNextBranchActions);
```

- **Observed failure at `e8ef0762` on Memory, JPA, Redis and MongoDB** (4 of 4 failed, 0 skipped): `AssertionError: Expecting actual: ["S2", "S22"] to contain exactly in any order: ["S2", "S21"]`.

### Replay 6: Separate checkpoint key isolation fails on JPA

- **Target test**: `AcquisitionContract.rollbackCheckpointUnderSeparateKeyRecordsStoreKeyHandling`
- **Replay assertions** (append at end of method):

```java
assertThat(readOther).isNotNull();
assertThat(readOther.getState()).isEqualTo("S1");
assertThat(readOther.getHistoryStates()).isEmpty();
assertThat(readId.getState()).isEqualTo("S3");
assertThat(readId.getHistoryStates()).containsExactlyEntriesOf(Map.of("S2", "S22"));
assertThat(freshIdState).containsExactly("S3");
```

- **Observed baseline results at `e8ef0762`** (0 skipped):
  - Memory, Redis and MongoDB: PASS.
  - JPA: FAIL (`AssertionError: Expecting actual not to be null` on `readOther`, with `readId` overwritten to `S1 {}` and `freshAcquisitionId=[S1]`).

## Portable contract execution and required-cases gate

Both new store cases are registered in `ci/required-persistence-cases.json` (40 required executions across memory, JPA, Redis and MongoDB). Start disposable Redis (`127.0.0.1:6379`) and MongoDB (`127.0.0.1:27017`) containers and run:

```sh
STARTED_AT=$(python3 -c 'from datetime import datetime, timezone; print(datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%f")[:-3] + "Z")')
./gradlew --no-parallel --continue \
  :spring-statemachine-core:test --tests '*CompleteSnapshotRollbackTests' --rerun \
  :spring-statemachine-data-common:test --tests '*MemoryAcquisitionContractTests' --rerun \
  :spring-statemachine-data-common:spring-statemachine-data-jpa:test --tests '*JpaAcquisitionContractTests' --rerun \
  :spring-statemachine-data-common:spring-statemachine-data-redis:test --tests '*RedisAcquisitionContractTests' --rerun \
  :spring-statemachine-data-common:spring-statemachine-data-mongodb:test --tests '*MongoDbAcquisitionContractTests' --rerun
python3 ci/verify-required-cases.py \
  --required ci/required-persistence-cases.json \
  --reports-dir . \
  --not-before "$STARTED_AT"
```

## Fresh suite results and skip explanation

Full applicable test suites run against unchanged production baseline `e8ef0762eac29cd4eabd7891a9d5ba7db4b923c9` with disposable `redis:7-alpine` (`127.0.0.1:6379`) and `mongo:7.0` (`127.0.0.1:27017`) containers:

- `:spring-statemachine-core:test`: 548 tests, 545 passed, 0 failed, 3 skipped (all 4 `CompleteSnapshotRollbackTests` passed with 0 skips).
- `:spring-statemachine-data-common:test`: 12 tests, 12 passed, 0 failed, 0 skipped.
- `:spring-statemachine-data-common:spring-statemachine-data-jpa:test`: 42 tests, 42 passed, 0 failed, 0 skipped.
- `:spring-statemachine-data-common:spring-statemachine-data-redis:test`: 35 tests, 35 passed, 0 failed, 0 skipped.
- `:spring-statemachine-data-common:spring-statemachine-data-mongodb:test`: 35 tests, 35 passed, 0 failed, 0 skipped.
- `ci/verify-required-cases.py`: 40 passed, 0 failed, 0 skipped, 0 missing, 0 stale (40 required).

Pre-existing core skips (unrelated to persistence or rollback):

- `StateDoActivityActionTests.testStateDoActionNotCancelledWithConfigTimeout`: `@Disabled("This test fails intermittently")` at line 295.
- `ActionSecurityTests.testActionExecutionAllowed` and `ActionSecurityTests.testActionExecutionDenied`: class-level `@Disabled("TODO: REACTOR rethink security things")` at line 60.
