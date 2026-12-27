# Complete Snapshot Rollback Verification and Isolated Replays (#54)

This document records the complete snapshot rollback results for #54 (under parent #21) across core persister tests and all four stores (memory, JPA, Redis and MongoDB), together with grouped failing replays for every confirmed discrepancy. The ordinary test suite stays green without asserting leaked history, extra initial-substate entry actions or key overwrites as expected behavior.

## Scope and target revisions

Keep the unchanged production baseline revision and the test harness revision distinct:

- **Unchanged production baseline revision**: `e8ef0762eac29cd4eabd7891a9d5ba7db4b923c9` (`git diff e8ef0762..HEAD -- '*/src/main/*'` is empty; no production code under `src/main` changed).
- **Core seam**: `StateMachinePersister.restore` in `CompleteSnapshotRollbackTests` (`spring-statemachine-core/src/test/java/org/springframework/statemachine/persist/CompleteSnapshotRollbackTests.java`).
- **Store seam**: `DefaultStateMachineService` and `StateMachineRuntimePersister` in `AcquisitionContract` (`spring-statemachine-data/src/testFixtures/java/org/springframework/statemachine/data/AcquisitionContract.java`), exercised by `MemoryAcquisitionContractTests`, `JpaAcquisitionContractTests`, `RedisAcquisitionContractTests` and `MongoDbAcquisitionContractTests`.
- **Observation rule**: Every rollback test observes history by entering through history states (`H2`, `H23`) and checking active leaves, inactive grandchildren, event acceptance, the next event and `stateEntry` action counts. No test reads the live machine's internal history field.
- **Fixture scope and identity declarations**: Every fixture declares `COMPLETE_SNAPSHOT` and carries a distinct business payload `orderId` in extended state (`order-1001` in core tests; `"order-" + UUID` distinct from storage UUID `id` in store tests). Portable tests acquire recovered instances through a separate `recoveryService` initialized with `"uninitialized-" + UUID`, proving `orderId` is restored from persistence rather than re-initialized locally.
- **Checked restore**: Every restore in the portable tests goes through `restoreSilently`. It clears the counters first, then requires no entry action and no write, the expected state and the expected `orderId`. Expected steps come from fixed tables written from the model definition.
- **Reused machines in the ordinary suite**: A reused machine must follow either the restored record or the known later history, with the exact active states and entry actions from the model. Only the initial-state entry of discrepancy 5 may occur in addition. The second result is a discrepancy, not an accepted rule. The strict comparison is in the replays.
- **Pre-rollback behavioral controls**: Every rollback test first runs a control with the same later events and no rollback. It enters each history state of its model and shows that the later state is remembered. The default and deep core models have only `H2`. The separate-key test checks records and a fresh acquisition, and does not enter history.
- **Out of scope**: Partial updates and order isolation (sibling ticket), a new format, identity metadata, migration design (#18) and production repairs (tracked in separate tickets).

## Core persister results (`StateMachinePersister.restore`)

All four core fixtures verify pre-rollback controls (`H2 -> S22 -> S22_DONE`, `H23 -> S232 -> S232_DONE`, deep `H2 -> S232 -> S232_DONE`), then compare fresh and reused machines after restoring the older complete snapshot at `S1` (all probes verify `activeAfterRestore=[S1]`, `restoreActionCounts={}`, `orderId=order-1001` and `ACCEPTED` on every supported event).

| Test case | Declared fixture scope | Target | Active after restore (restore actions) | History re-entry active leaves (entry actions) | Next event active leaves (entry actions) | Matches contract? |
| --- | --- | --- | --- | --- | --- | --- |
| `rollbackUnsetHistoryIntoFreshAndReusedMachines` (`H2`) | `COMPLETE_SNAPSHOT`, `order-1001`, unset `H2`/`H23` | Fresh | `[S1]` (`{}`) | `[S2, S21]` (`{S2=1, S21=1}`) | `[S2, S21_DONE]` (`{S21_DONE=1}`) | Yes |
| `rollbackUnsetHistoryIntoFreshAndReusedMachines` (`H2`) | `COMPLETE_SNAPSHOT`, `order-1001`, unset `H2`/`H23` | Reused | `[S1]` (`{}`) | `[S2, S22]` (`{S2=1, S21=1, S22=1}`) | `[S2, S22_DONE]` (`{S22_DONE=1}`) | **No** (Discrepancy 1) |
| `rollbackUnsetHistoryIntoFreshAndReusedMachines` (`H23`) | `COMPLETE_SNAPSHOT`, `order-1001`, unset `H2`/`H23` | Fresh | `[S1]` (`{}`) | `[S2, S23, S231]` (`{S23=1, S231=1}`) | `[S2, S23, S231_DONE]` (`{S231_DONE=1}`) | Yes |
| `rollbackUnsetHistoryIntoFreshAndReusedMachines` (`H23`) | `COMPLETE_SNAPSHOT`, `order-1001`, unset `H2`/`H23` | Reused | `[S1]` (`{}`) | `[S2, S23, S232]` (`{S23=1, S231=1, S232=1}`) | `[S2, S23, S232_DONE]` (`{S232_DONE=1}`) | **No** (Discrepancy 2) |
| `rollbackUnsetHistoryWithDefaultTransitionIntoFreshAndReusedMachines` | `COMPLETE_SNAPSHOT`, `order-1001`, unset `H2`, default `S2_DEFAULT` | Fresh | `[S1]` (`{}`) | `[S2, S2_DEFAULT]` (`{S2=1, S21=1, S2_DEFAULT=1}`) | `[S2, S2_DEFAULT_DONE]` (`{S2_DEFAULT_DONE=1}`) | **No** (leaves match; extra `S21=1` action, Discrepancy 5) |
| `rollbackUnsetHistoryWithDefaultTransitionIntoFreshAndReusedMachines` | `COMPLETE_SNAPSHOT`, `order-1001`, unset `H2`, default `S2_DEFAULT` | Reused | `[S1]` (`{}`) | `[S2, S22]` (`{S2=1, S21=1, S22=1}`) | `[S2, S22_DONE]` (`{S22_DONE=1}`) | **No** (Discrepancies 1 and 5) |
| `rollbackUnsetDeepHistoryIntoFreshAndReusedMachines` | `COMPLETE_SNAPSHOT`, `order-1001`, unset deep `H2` | Fresh | `[S1]` (`{}`) | `[S2, S21]` (`{S2=1, S21=1}`) | `[S2, S21_DONE]` (`{S21_DONE=1}`) | Yes |
| `rollbackUnsetDeepHistoryIntoFreshAndReusedMachines` | `COMPLETE_SNAPSHOT`, `order-1001`, unset deep `H2` | Reused | `[S1]` (`{}`) | `[S2, S23, S232]` (`{S2=1, S21=1, S23=1, S231=1, S232=1}`) | `[S2, S23, S232_DONE]` (`{S232_DONE=1}`) | **No** (Discrepancy 3) |
| `rollbackEarlierPopulatedHistoryReplacesDirectHistoryOnReusedMachine` (`H2`) | `COMPLETE_SNAPSHOT`, `order-1001`, `H2=S2A`, unset `H23` | Fresh / Reused | `[S1]` (`{}`) | `[S2, S2A]` (`{S2=1, S21=1, S2A=1}`) | `[S2, S2A_DONE]` (`{S2A_DONE=1}`) | **No** (direct `H2` replaced and fresh/reused match; extra `S21=1` action, Discrepancy 5) |
| `rollbackEarlierPopulatedHistoryReplacesDirectHistoryOnReusedMachine` (`H23`) | `COMPLETE_SNAPSHOT`, `order-1001`, `H2=S2A`, unset `H23` | Fresh | `[S1]` (`{}`) | `[S2, S23, S231]` (`{S23=1, S231=1}`) | `[S2, S23, S231_DONE]` (`{S231_DONE=1}`) | Yes |
| `rollbackEarlierPopulatedHistoryReplacesDirectHistoryOnReusedMachine` (`H23`) | `COMPLETE_SNAPSHOT`, `order-1001`, `H2=S2A`, unset `H23` | Reused | `[S1]` (`{}`) | `[S2, S23, S232]` (`{S23=1, S231=1, S232=1}`) | `[S2, S23, S232_DONE]` (`{S232_DONE=1}`) | **No** (Discrepancy 2 persists even when `H2` is overwritten) |

## Four-store portable rollback results (`AcquisitionContract`)

### In-place rollback (`completeSnapshotRollbackAcrossFreshAcquisitionAndReusedMachine`)

Memory, JPA, Redis and MongoDB produced identical behavioral outcomes for in-place rollback under storage key `id` with distinct business payload `orderId` (`COMPLETE_SNAPSHOT`, `state=S1`, `history={}`, `orderId="order-<uuid>"`). Pre-rollback controls proved `H2 -> S22 -> S22_DONE` and `H23 -> S232 -> S232_DONE` on all four stores.

| Store | Actual key pattern after rollback | Independent read before / after rollback | Fresh acquisition (`recoveryService.acquireStateMachine(id)`) | Reused machine (`persister.restore(reused, id)`) |
| --- | --- | --- | --- | --- |
| Memory | `memory:<id>(machineId=<id>,state=S1)` | `<id> S3 {S2=S22} orderId=<orderId>` / `<id> S1 {} orderId=<orderId>` | `[S1]`, `orderId=<orderId>`, `{}` actions, `{}` writes; `H2` -> `[S2, S21]` (`{S2=1, S21=1}`) -> `[S2, S21_DONE]` (`{S21_DONE=1}`); `H23` -> `[S2, S23, S231]` (`{S23=1, S231=1}`) -> `[S2, S23, S231_DONE]` (`{S231_DONE=1}`) | `[S1]`, `orderId=<orderId>`, `{}` actions; `H2` -> `[S2, S22]` (`{S2=1, S21=1, S22=1}`) -> `[S2, S22_DONE]` (`{S22_DONE=1}`); `H23` -> `[S2, S23, S232]` (`{S23=1, S231=1, S232=1}`) -> `[S2, S23, S232_DONE]` (`{S232_DONE=1}`) |
| JPA | `state_machine.machine_id=<id>(state=S1)` | Same as Memory | Identical to Memory | Identical to Memory |
| Redis | `RedisRepositoryStateMachine:<id>(exists=true,id=<id>,machineId=<id>,state=S1)` | Same as Memory | Identical to Memory | Identical to Memory |
| MongoDB | `MongoDbRepositoryStateMachine._id=<id>(machineId=<id>,state=S1)` | Same as Memory | Identical to Memory | Identical to Memory |

### Separate checkpoint key (`rollbackCheckpointUnderSeparateKeyRecordsStoreKeyHandling`)

Writing the older complete snapshot (`context.getId() == id`, `state=S1`, `history={}`, `orderId="order-<uuid>"`) under separate key `other` exposes a key-handling discrepancy in JPA. Ordinary tests require the written `S1 {}` snapshot with `orderId` to remain readable on every store (preventing silent write loss) and require full two-key isolation on key-honoring stores (memory, Redis and MongoDB); strict JPA key isolation is verified in Replay 6.

**Repaired by #101.** JPA now writes under the caller's key. The ordinary test requires two isolated keys on every store. The table below records the results before the repair.

| Store | Actual stored keys after `store.write(olderSnapshot, other)` | Independent read `store.read(id)` | Independent read `store.read(other)` | Fresh acquisition of `id` |
| --- | --- | --- | --- | --- |
| Memory | `memory:<id>(machineId=<id>,state=S3)`, `memory:<other>(machineId=<id>,state=S1)` | `<id> S3 {S2=S22} orderId=<orderId>` | `<id> S1 {} orderId=<orderId>` | `[S3]`, `orderId=<orderId>` |
| JPA | `state_machine.machine_id=<id>(state=S1)` (only one row; `other` absent) | `<id> S1 {} orderId=<orderId>` (**overwritten**) | `null` (**missing**) | `[S1]` (**overwritten**), `orderId=<orderId>` |
| Redis | `RedisRepositoryStateMachine:<id>(exists=true,id=<id>,machineId=<id>,state=S3)`, `RedisRepositoryStateMachine:<other>(exists=true,id=<other>,machineId=<id>,state=S1)` | `<id> S3 {S2=S22} orderId=<orderId>` | `<id> S1 {} orderId=<orderId>` | `[S3]`, `orderId=<orderId>` |
| MongoDB | `MongoDbRepositoryStateMachine._id=<id>(machineId=<id>,state=S3)`, `MongoDbRepositoryStateMachine._id=<other>(machineId=<id>,state=S1)` | `<id> S3 {S2=S22} orderId=<orderId>` | `<id> S1 {} orderId=<orderId>` | `[S3]`, `orderId=<orderId>` |

## Root causes of confirmed discrepancies

1. **Direct unset shallow history retained on reused machine (`AbstractStateMachine.java:837-886`)**: `resetStateMachineReactively` resolves the history target from `stateMachineContext.getHistoryStates()` and calls `setState(h)` only when `h != null`. When a complete snapshot omits a history owner (`h == null`), `HistoryPseudoState` retains the later run's remembered state (`S22`, also bypassing default transition `S2_DEFAULT`).
2. **Inactive nested branch grandchild history retained on reused machine (`AbstractStateMachine.java:859-880`)**: The same `h != null` guard is the cause. The restore visits every nested machine through `doWithAllRegions` (`AbstractStateMachine.java:556-568`), also under inactive states. When the record has no history for `S23`, no state matches and `H23` keeps `S232`, even when `H2` is overwritten (`S22` to `S2A`).
3. **Unset deep history retains later grandchild on reused machine (`AbstractStateMachine.java:859-880`)**: The same `h != null` guard leaves deep history `H2` pointing at grandchild `S232`.
4. **JPA write ignores `contextObj` (`JpaRepositoryStateMachinePersist.java:81-87`)**: `JpaRepositoryStateMachinePersist.build` sets `@Id machineId = context.getId()` and ignores `contextObj`, whereas `RepositoryStateMachinePersist.read` queries `findById(contextObj.toString())`. `RedisRepositoryStateMachinePersist` and `MongoDbRepositoryStateMachinePersist` store `id = contextObj.toString()` separately from `machineId = context.getId()`.
5. **Extra initial-substate entry action on non-initial history targets (`StateMachineState.java:183-219`), an open question**: `GLOSSARY.md` says that history re-entry "includes the entry actions along the selected path". No repository document says that other entry actions are excluded. The replay assertions for this item are therefore experimental and need a human decision. Re-entering composite state `S2` through `H2` to a non-initial target (`S2_DEFAULT`, `S2A` or `S22`) or entering `S23` through `H23` to `S232` starts the submachine without disabling its initial transition, firing `S21` (or `S231`) entry actions alongside the selected target path.

## Out-of-scope discovery observed during verification

- **Unset child history NPE in runtime persister (#7 / #15)**: Entering `S2` (with unset `H2`) or `S23` (with unset `H23`) during fresh-acquisition re-entry triggers `AbstractPersistingStateMachineInterceptor.postStateChange` -> `buildStateMachineContext` line 190 (`NullPointerException` on `HistoryPseudoState.getState().getId()`). `AbstractStateMachine` catches and logs the warning while establishing `[S2, S21]` and `[S2, S23, S231]` in memory.

## Grouped failing replays (kept out of the ordinary suite)

Every replay below uses JUnit 5 `assertAll` (`import static org.junit.jupiter.api.Assertions.assertAll;`) so no earlier mismatch masks downstream leaves, inactive grandchildren, next events or action counts. All six replays were executed against unchanged production baseline `e8ef0762eac29cd4eabd7891a9d5ba7db4b923c9` with zero skips, producing 34 grouped assertion failures across 9 failing test executions.

### Focused replay command

```sh
./gradlew --no-parallel --continue \
  :spring-statemachine-core:test --tests '*CompleteSnapshotRollbackTests' --rerun \
  :spring-statemachine-data-common:test --tests '*MemoryAcquisitionContractTests.completeSnapshotRollbackAcrossFreshAcquisitionAndReusedMachine' --tests '*MemoryAcquisitionContractTests.rollbackCheckpointUnderSeparateKeyRecordsStoreKeyHandling' --rerun \
  :spring-statemachine-data-common:spring-statemachine-data-jpa:test --tests '*JpaAcquisitionContractTests.completeSnapshotRollbackAcrossFreshAcquisitionAndReusedMachine' --tests '*JpaAcquisitionContractTests.rollbackCheckpointUnderSeparateKeyRecordsStoreKeyHandling' --rerun \
  :spring-statemachine-data-common:spring-statemachine-data-redis:test --tests '*RedisAcquisitionContractTests.completeSnapshotRollbackAcrossFreshAcquisitionAndReusedMachine' --tests '*RedisAcquisitionContractTests.rollbackCheckpointUnderSeparateKeyRecordsStoreKeyHandling' --rerun \
  :spring-statemachine-data-common:spring-statemachine-data-mongodb:test --tests '*MongoDbAcquisitionContractTests.completeSnapshotRollbackAcrossFreshAcquisitionAndReusedMachine' --tests '*MongoDbAcquisitionContractTests.rollbackCheckpointUnderSeparateKeyRecordsStoreKeyHandling' --rerun
```

### Replay 1: Unset shallow `H2` and inactive grandchild `H23` on reused machine (8 grouped failures)

- **Target test**: `CompleteSnapshotRollbackTests.rollbackUnsetHistoryIntoFreshAndReusedMachines`
- **Replay assertions** (append before `finally`):

```java
assertAll("Replay 1: reused shallow H2 and inactive grandchild H23 must match fresh",
		() -> assertThat(reusedH2.activeAfterReenter()).containsExactlyInAnyOrderElementsOf(freshH2.activeAfterReenter()),
		() -> assertThat(reusedH2.reenterActionCounts()).isEqualTo(freshH2.reenterActionCounts()),
		() -> assertThat(reusedH2.activeAfterNextEvent()).containsExactlyInAnyOrderElementsOf(freshH2.activeAfterNextEvent()),
		() -> assertThat(reusedH2.nextEventActionCounts()).isEqualTo(freshH2.nextEventActionCounts()),
		() -> assertThat(reusedH23.activeAfterReenter()).containsExactlyInAnyOrderElementsOf(freshH23.activeAfterReenter()),
		() -> assertThat(reusedH23.reenterActionCounts()).isEqualTo(freshH23.reenterActionCounts()),
		() -> assertThat(reusedH23.activeAfterNextEvent()).containsExactlyInAnyOrderElementsOf(freshH23.activeAfterNextEvent()),
		() -> assertThat(reusedH23.nextEventActionCounts()).isEqualTo(freshH23.nextEventActionCounts()));
```

- **Observed baseline result at `e8ef0762`**: 8 grouped failures:
  1. `reusedH2` active leaves: `["S2", "S22"]` vs expected `["S2", "S21"]`
  2. `reusedH2` re-entry counts: `{S2=1, S21=1, S22=1}` vs expected `{S2=1, S21=1}`
  3. `reusedH2` next leaves: `["S2", "S22_DONE"]` vs expected `["S2", "S21_DONE"]`
  4. `reusedH2` next counts: `{S22_DONE=1}` vs expected `{S21_DONE=1}`
  5. `reusedH23` active leaves: `["S2", "S23", "S232"]` vs expected `["S2", "S23", "S231"]`
  6. `reusedH23` re-entry counts: `{S23=1, S231=1, S232=1}` vs expected `{S23=1, S231=1}`
  7. `reusedH23` next leaves: `["S2", "S23", "S232_DONE"]` vs expected `["S2", "S23", "S231_DONE"]`
  8. `reusedH23` next counts: `{S232_DONE=1}` vs expected `{S231_DONE=1}`

### Replay 2: Default history transition bypassed on reused machine and extra `S21` entry on `S2_DEFAULT` (5 grouped failures)

- **Target test**: `CompleteSnapshotRollbackTests.rollbackUnsetHistoryWithDefaultTransitionIntoFreshAndReusedMachines`
- **Replay assertions** (append before `finally`):

```java
assertAll("Replay 2: default history rollback and selected-path entry actions",
		() -> assertThat(reusedProbe.activeAfterReenter()).containsExactlyInAnyOrderElementsOf(freshProbe.activeAfterReenter()),
		() -> assertThat(reusedProbe.reenterActionCounts()).isEqualTo(Map.of("S2", 1, "S2_DEFAULT", 1)),
		() -> assertThat(reusedProbe.activeAfterNextEvent()).containsExactlyInAnyOrderElementsOf(freshProbe.activeAfterNextEvent()),
		() -> assertThat(reusedProbe.nextEventActionCounts()).isEqualTo(freshProbe.nextEventActionCounts()),
		() -> assertThat(freshProbe.reenterActionCounts()).isEqualTo(Map.of("S2", 1, "S2_DEFAULT", 1)));
```

- **Observed baseline result at `e8ef0762`**: 5 grouped failures:
  1. `reusedProbe` active leaves: `["S2", "S22"]` vs expected `["S2", "S2_DEFAULT"]`
  2. `reusedProbe` re-entry counts: `{S2=1, S21=1, S22=1}` vs expected `{S2=1, S2_DEFAULT=1}`
  3. `reusedProbe` next leaves: `["S2", "S22_DONE"]` vs expected `["S2", "S2_DEFAULT_DONE"]`
  4. `reusedProbe` next counts: `{S22_DONE=1}` vs expected `{S2_DEFAULT_DONE=1}`
  5. `freshProbe` selected-path re-entry counts: `{S2=1, S21=1, S2_DEFAULT=1}` vs expected `{S2=1, S2_DEFAULT=1}`

### Replay 3: Unset deep history retains later grandchild `S232` on reused machine (4 grouped failures)

- **Target test**: `CompleteSnapshotRollbackTests.rollbackUnsetDeepHistoryIntoFreshAndReusedMachines`
- **Replay assertions** (append before `finally`):

```java
assertAll("Replay 3: deep history rollback must clear later grandchild",
		() -> assertThat(reusedProbe.activeAfterReenter()).containsExactlyInAnyOrderElementsOf(freshProbe.activeAfterReenter()),
		() -> assertThat(reusedProbe.reenterActionCounts()).isEqualTo(freshProbe.reenterActionCounts()),
		() -> assertThat(reusedProbe.activeAfterNextEvent()).containsExactlyInAnyOrderElementsOf(freshProbe.activeAfterNextEvent()),
		() -> assertThat(reusedProbe.nextEventActionCounts()).isEqualTo(freshProbe.nextEventActionCounts()));
```

- **Observed baseline result at `e8ef0762`**: 4 grouped failures:
  1. `reusedProbe` active leaves: `["S2", "S23", "S232"]` vs expected `["S2", "S21"]`
  2. `reusedProbe` re-entry counts: `{S2=1, S21=1, S23=1, S231=1, S232=1}` vs expected `{S2=1, S21=1}`
  3. `reusedProbe` next leaves: `["S2", "S23", "S232_DONE"]` vs expected `["S2", "S21_DONE"]`
  4. `reusedProbe` next counts: `{S232_DONE=1}` vs expected `{S21_DONE=1}`

### Replay 4: Inactive grandchild `H23` leaks `S232` and populated `S2A` fires extra `S21` entry (6 grouped failures)

- **Target test**: `CompleteSnapshotRollbackTests.rollbackEarlierPopulatedHistoryReplacesDirectHistoryOnReusedMachine`
- **Replay assertions** (append before `finally`):

```java
assertAll("Replay 4: inactive grandchild H23 clearance and exact S2A selected-path entry actions",
		() -> assertThat(reusedH23Probe.activeAfterReenter()).containsExactlyInAnyOrderElementsOf(freshH23Probe.activeAfterReenter()),
		() -> assertThat(reusedH23Probe.reenterActionCounts()).isEqualTo(freshH23Probe.reenterActionCounts()),
		() -> assertThat(reusedH23Probe.activeAfterNextEvent()).containsExactlyInAnyOrderElementsOf(freshH23Probe.activeAfterNextEvent()),
		() -> assertThat(reusedH23Probe.nextEventActionCounts()).isEqualTo(freshH23Probe.nextEventActionCounts()),
		() -> assertThat(freshH2Probe.reenterActionCounts()).isEqualTo(Map.of("S2", 1, "S2A", 1)),
		() -> assertThat(reusedH2Probe.reenterActionCounts()).isEqualTo(Map.of("S2", 1, "S2A", 1)));
```

- **Observed baseline result at `e8ef0762`**: 6 grouped failures:
  1. `reusedH23Probe` active leaves: `["S2", "S23", "S232"]` vs expected `["S2", "S23", "S231"]`
  2. `reusedH23Probe` re-entry counts: `{S23=1, S231=1, S232=1}` vs expected `{S23=1, S231=1}`
  3. `reusedH23Probe` next leaves: `["S2", "S23", "S232_DONE"]` vs expected `["S2", "S23", "S231_DONE"]`
  4. `reusedH23Probe` next counts: `{S232_DONE=1}` vs expected `{S231_DONE=1}`
  5. `freshH2Probe` selected-path re-entry counts: `{S2=1, S21=1, S2A=1}` vs expected `{S2=1, S2A=1}`
  6. `reusedH2Probe` selected-path re-entry counts: `{S2=1, S21=1, S2A=1}` vs expected `{S2=1, S2A=1}`

### Replay 5: Reused machine follows later history on all four stores (2 grouped failures per store)

- **Target test**: `AcquisitionContract.completeSnapshotRollbackAcrossFreshAcquisitionAndReusedMachine`
- **Replay assertions** (append at end of method):

```java
assertAll("Replay 5",
		() -> assertThat(reusedH2).isEqualTo(UNSET_H2),
		() -> assertThat(reusedH23).isEqualTo(UNSET_H23));
```

Each comparison covers the active states and entry actions of every step.

- **Observed result at `e8ef0762`**: memory, JPA, Redis and MongoDB each fail both comparisons, with no skips.
  - `H2`: `[S2, S22]` then `[S2, S22_DONE]`, expected `[S2, S21]` then `[S2, S21_DONE]`.
  - `H23`: `[S2, S23, S232]` then `[S2, S23, S232_DONE]`, expected `[S2, S23, S231]` then `[S2, S23, S231_DONE]`.

### Replay 6: Separate checkpoint key fails on JPA (3 grouped failures, #101)

- **Repaired by #101**: these assertions are now part of the ordinary test, so this replay is historical. Run it at harness revision `468a84e6`, which contains the test and has the same production code as `e8ef0762`.
- **Target test**: `AcquisitionContract.rollbackCheckpointUnderSeparateKeyRecordsStoreKeyHandling`
- **Replay assertions** (insert before `if (honorsDistinctContextKey() || readOther != null)`):

```java
assertAll("Replay 6",
		() -> assertThat(keys).hasSize(2),
		() -> assertRecord(readOther, "S1", Map.of(), orderId),
		() -> assertRecord(readId, "S3", Map.of("S2", "S22"), orderId));
```

- **Observed result at `e8ef0762`**: memory, Redis and MongoDB pass. JPA fails all three: one row, nothing under `other`, and `S1` without history under `id`.

## Portable contract execution and required-cases gate

Both store cases are registered in `ci/required-persistence-cases.json` (40 required executions across memory, JPA, Redis and MongoDB). Start disposable Redis (`127.0.0.1:6379`) and MongoDB (`127.0.0.1:27017`) containers and run:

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
