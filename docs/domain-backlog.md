# From domain review to regression tests

Follow-up to the [interview register](domain-review.md) on 2026-12-21. Issue numbers refer to [eoliphan/spring-statemachine](https://github.com/eoliphan/spring-statemachine/issues). This is a proposed mapping for review. GitHub remains the tracker.

## Order of work

1. **Protect saved data.** Use #4 and #13 as controls. Reproduce the timing cases from #14 in Java before #15 changes child writes under #7. A null check alone turns a failed save into a potentially destructive replacement.
2. **Verify what recovery means.** Compare active leaf, remembered target, next event and side effects independently. Run #8 and #16–#18 on fresh and reused machines, then #9 with partial failure. Preserve ambiguous records for diagnosis under [ADR 0002](adr/0002-recoverable-snapshot-migration.md).
3. **Prevent duplicate work.** Keep #2 and #6 as controls for #12. Check timers and deferred events across lifecycle boundaries. A successful final state alone cannot detect a transient write or repeated action.

## Coverage of the register

| Questions | Existing work | Proposed addition or gap |
| --- | --- | --- |
| Q4, Q13–15 | [ADR 0001](adr/0001-documented-contracts-and-compatibility.md) | Apply standards, guide, history, modeling and compatibility review to each discrepancy. |
| Q1–2, Q5, Q8–9, Q28 | #6, #12 cover part of startup | Compare manual stop, restored END, both orders of region completion and a delayed parent activity. Observe visibility, completion events and automatic stop separately. |
| Q3, Q6, Q17, Q29, Q38, Q52 | #2, #4, #6, #12 | Test timers before explicit start through reset and deferred acquisition. Count firings and check the first period after startup. |
| Q7, Q10–12, Q16 | #8, #16–18 | Require correct owner and active leaf even with reordered children. Confirm what duplicate IDs the factory accepts. |
| Q18, Q20, Q50 | #16 covers restoration | Check ordinary initial visits, remembered END without a default, and DRAFT active with APPROVAL remembered before and after exit. |
| Q19, Q21–24, Q43 | #7, #13–15, #19 | Gate child saves during entry. Compare vetoes for ordinary, resolved and fork targets. Distinguish failed actions from abandoned entry. |
| Q25–27, Q30–32, Q48–49 | #13, #16–18 | Compare rollback with partial update, including inactive descendants and reuse across logical identities. Exercise a known rename and an ambiguous split. |
| Q33–37, Q51 | No dedicated issue found | Check receipt versus completion, caller retries, sibling acceptance, nested deferral and discard on unsuccessful recall. Repeat after restart and reset. |
| Q39–42, Q44–47 | #9 covers reset | Fail the last child. Check processing stays blocked until valid recovery, preserve unrelated errors and test ensemble rejoin. |

Under #1, use #5 to enforce execution once contracts are stable. Use #10 for generated histories and #11 to check whether tests catch deliberately broken behavior. #3 remains an independent security regression.

**Proposed new investigations**, in order, are failed-write veto across transition paths, snapshot rollback and identity isolation, timer and deferred work across restart, completion timing, history selection after ordinary visits, and event receipt versus retry. Keep existing issues for their covered cases. Review scope before filing or editing anything.

## Local evidence on f3e75af2

The six local suites (core, Kryo, common data, JPA, Redis and MongoDB) reported 622 passes, no failures and three skips in StateDoActivityActionTests and ActionSecurityTests. All new tests executed. These results include local changes beyond the pushed baseline.

### Acquisition (#4)

Run against disposable Redis and MongoDB on the test defaults. JPA uses HSQLDB. Require two executed cases per backend and inspect XML for skips.

```sh
./gradlew --no-parallel --continue \
  :spring-statemachine-data-common:test --tests '*AcquisitionContractTests' \
  :spring-statemachine-data-common:spring-statemachine-data-jpa:test --tests '*AcquisitionContractTests' \
  :spring-statemachine-data-common:spring-statemachine-data-redis:test --tests '*AcquisitionContractTests' \
  :spring-statemachine-data-common:spring-statemachine-data-mongodb:test --tests '*AcquisitionContractTests'
```

Both cases passed on memory, JPA, Redis and MongoDB. In an isolated copy with only core production sources replaced by those from 31fef25f (before #2), all eight failed. Deferred acquisition created a record on a miss. Reacquisition ran the initial action and wrote A over B.

To add a backend, extend AcquisitionContract from the common test fixtures. Supply the real runtime persister in openStore, call recordWrite before delegating each write, and remove only the generated id and other keys in closeStore. Apply the backend's availability condition and tag. ZooKeeper's distributed interface has different semantics.

### History (#13 → #14 and #15)

```sh
./gradlew --no-parallel :spring-statemachine-core:test --tests '*HistoryWriteTests' \
  :spring-statemachine-kryo:test --tests '*LegacyContextFixtureTests'
```

The initial root save wrote S1. Opening S22 wrote S22. Switching from S2 to S3 wrote S3 with S2 → S22 under the order key before child initialization. Both live machines reached S31 under S3 and still remembered S22 under S2.

| S3 declaration | Child initialization | Final read of order |
| --- | --- | --- |
| Unset history marker | Null target dereferenced during post-change save | S3 with S2 → S22, missing leaf |
| No marker | Replaced the same record | S31 without S2 → S22 |

In an isolated copy, both variants failed with these assertions after reading latest in HistoryWriteTests.traceSibling. Transfer them to #15 with release and reacquisition checks. The green characterization checks the write sequence and live history without requiring data loss.

```java
assertThat(latest.getState()).isEqualTo("S31");
assertThat(latest.getHistoryStates()).containsEntry("S2", "S22");
```

LegacyContextFixtureTests pins two original Base64 records from `f3e75af2`, a current-writer two-child record and a reconstructed V1 two-child record. See [persistence fixtures and replays](persistence-fixtures-and-replays.md) for fixture classification, provenance, regeneration commands and the isolated failing replays for #15 and #18.

### Failed-write veto (#20 → #52)

`AcquisitionContract` injects write failures inside `recordWrite` before adapter delegation with no changes to the memory, JPA, Redis or MongoDB adapters. On `b7a03543`, all four stores behaved identically: the ordinary path honored the failed-write veto (`[S1]`, zero entry effects), while the choice path established `C1` with its entry effect and the history path established `[S2, S22]` and overwrote the stored `S3 {S2=S22}` record with child initial `S21 {null=S22}`. See [failed-write veto replays](failed-write-veto-replays.md) for full counts, traces, compatibility notes and bounded failing replays.

### Complete snapshot rollback (#21 → #54)

`CompleteSnapshotRollbackTests` (`StateMachinePersister.restore`) and `AcquisitionContract` (`DefaultStateMachineService` across memory, JPA, Redis and MongoDB) verify complete snapshot rollback with explicit `COMPLETE_SNAPSHOT` scope, distinct `orderId` business payloads, independent pre-rollback behavioral controls, unset shallow, default and deep history, and an inactive nested branch (`S23`/`H23`). On `e8ef0762`, fresh acquisitions honored the older complete snapshot on all four stores, reused machines retained later `H2` and inactive grandchild `H23` history, non-initial history targets (`S2_DEFAULT`, `S2A`, `S22`, `S232`) fired an extra initial-substate entry action (`S21`/`S231`), and JPA ignored `contextObj` when saving a checkpoint under a separate key. See [complete snapshot rollback replays](complete-snapshot-rollback-replays.md) for fixture declarations, actual store keys, commands, fresh results and grouped failing replays.

### Composite completion (#26 → #58)

`CompletionEventTests` replaces the empty submachine-with-activity method with discovered, bounded gated tests across simple, single-region submachine and two-region orthogonal states (with and without parent `stateDo`, across sequential, reverse, concurrent and parallel execution orders), enforcing accepted events, explicit normal activity return, causal ordering and bounded count stability. On `e8ef0762`, the simple-state control and all two-region orthogonal-without-activity cases pass in the ordinary suite (`1` parent exit, `1` completion transition, `1` transition effect after the final release). Eight strict discrepancy cases (single-region premature completion on `S21`, and dropped `stateDo` on both `StateMachineState` and `RegionState`) carry `@Tag("discrepancy-replay")` so they stay outside ordinary test selection while remaining executable via `-PstatemachineIncludeTags=discrepancy-replay`. #104 later repaired the premature completion of the single-region submachine without an activity (D1), so seven of the eight cases keep the tag. See [composite completion replays](composite-completion-replays.md) for commands, fresh failures, root causes and compatibility notes.

See the [model experiments](../models/README.md) for #12 and #14, including deliberately failing controls and remaining Java coverage.
