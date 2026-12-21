# Domain review register

Local review of `boot4` at `a15f71d2`, including the unpublished [#6 fix](https://github.com/eoliphan/spring-statemachine/issues/6). Q numbers refer to the domain interview. The [glossary](../GLOSSARY.md) describes intended behavior. [ADR 0001](adr/0001-documented-contracts-and-compatibility.md) records how to weigh conflicting evidence (Q4, Q13–Q15). [ADR 0002](adr/0002-recoverable-snapshot-migration.md) covers recovery across upgrades.

This review used source inspection and historical evidence. The scenarios below are proposed checks. No test suite or formal model was run during the interview. Issue links indicate related work, and an agreed outcome can still differ from the current implementation.

## Questions without a dedicated fork issue found

### Q8–Q9 follow-up · When is a completion event ready?

[Upstream #466](https://github.com/spring-attic/spring-statemachine/issues/466) distinguishes finishing the child regions from finishing the enclosing state's own activities. [Child completion](../spring-statemachine-core/src/main/java/org/springframework/statemachine/state/AbstractState.java#L252) and [activity completion](../spring-statemachine-core/src/main/java/org/springframework/statemachine/state/AbstractState.java#L464) follow separate paths. The [commented call](../spring-statemachine-core/src/main/java/org/springframework/statemachine/state/AbstractState.java#L257) would invoke a listener that dispatches [triggerless transitions](../spring-statemachine-core/src/main/java/org/springframework/statemachine/support/AbstractStateMachine.java#L294). Its absence alone does not establish a missing wait. The [submachine test with a state action](../spring-statemachine-core/src/test/java/org/springframework/statemachine/state/CompletionEventTests.java#L76) is empty and unannotated.

**Q28 agreed.** The completion event waits for both. Delay the parent activity, then reverse the order and delay the child. Check when the completion event occurs, how often the transition fires and whether the parent remains active until both finish. Repeat for parallel regions and a parent without an activity.

### Q3, Q6 follow-up · What can a timer do before startup?

[Upstream #386](https://github.com/spring-attic/spring-statemachine/issues/386) and commit `0753f712` separate reset from machine startup. [Upstream #381](https://github.com/spring-attic/spring-statemachine/issues/381) explains why timers need attention on restore. [Reset](../spring-statemachine-core/src/main/java/org/springframework/statemachine/support/AbstractStateMachine.java#L893) starts the restored state's lifecycle, which [arms triggers](../spring-statemachine-core/src/main/java/org/springframework/statemachine/state/AbstractState.java#L363). Arming alone does not prove event processing.

**Q29 and Q38 agreed.** No timer-driven transition or business effect may occur before startup. Use direct reset or [service acquisition with startup disabled](../spring-statemachine-core/src/main/java/org/springframework/statemachine/service/DefaultStateMachineService.java#L83) to defer startup beyond the configured delay. The [standard persister](../spring-statemachine-core/src/main/java/org/springframework/statemachine/persist/AbstractStateMachinePersister.java#L67) starts the machine during restoration. Observe scheduling, expiration, delivery, state changes and writes separately. From startup, check for a full one-shot delay and no replay of missed periodic intervals. Compare the [existing timer test](../spring-statemachine-core/src/test/java/org/springframework/statemachine/StateMachineResetTests.java#L241), which starts immediately. Check compatibility for applications that depend on elapsed time or absolute deadlines.

**Q52 agreed.** Start a fresh periodic schedule using the configured timing at restored startup. Vary the offline duration and compare the first firing with a fresh start. Check for missed-interval bursts and distinguish an immediate configured first firing from replay.

### Q20 · Does an ordinary initial visit count as history?

**Intent established in part.** [Upstream #182](https://github.com/spring-attic/spring-statemachine/issues/182) and [the original change](https://github.com/spring-attic/spring-statemachine/commit/f72e4dad9e4008efb37b9166cc688737f2d41fa3) explain why startup must preserve restored history. The [initial-transition exclusion](../spring-statemachine-core/src/main/java/org/springframework/statemachine/support/AbstractStateMachine.java#L1281) also applies to fresh visits. The evidence leaves open whether the ordinary exit and re-entry case was considered.

Use three runs with an initial state DRAFT and a different history default REVIEW.

1. Enter through history without a prior visit. Expect REVIEW.
2. Enter DRAFT normally, exit the enclosing state without another local transition, then re-enter through history. The agreed expectation is DRAFT.
3. Restore a previously remembered third state, APPROVAL. Startup must preserve it for the next history entry.

Compare the selected state and entry actions with and without a save and reload. If the second case differs, check compatibility for callers relying on REVIEW. Related work includes [#16](https://github.com/eoliphan/spring-statemachine/issues/16) and [#14](https://github.com/eoliphan/spring-statemachine/issues/14).

### Q1–Q2, Q5 · Can completion change without losing stopped state?

An unstarted machine and a machine manually stopped at a nonterminal state are both incomplete. With no current state, [the implementation](../spring-statemachine-core/src/main/java/org/springframework/statemachine/support/AbstractStateMachine.java#L517) reports completion whenever the machine is not running. The [restart regression](../spring-statemachine-core/src/test/java/org/springframework/statemachine/StateMachineResetTriggerlessTests.java#L355) protects visibility of the previous state while startup is in progress.

**Contract discrepancy.** Compare the [public contract](../spring-statemachine-core/src/main/java/org/springframework/statemachine/region/Region.java#L152) with [completion reporting](../spring-statemachine-core/src/main/java/org/springframework/statemachine/support/AbstractStateMachine.java#L517) and [state lookup](../spring-statemachine-core/src/main/java/org/springframework/statemachine/support/AbstractStateMachine.java#L185). Observe an unstarted machine, manual stop at B, restart and an actual end. Check the stop callback separately from the subsequent query. Preserve B for inspection and persistence until replaced. Check callers that use completion to release resources. Related regression coverage in [#6](https://github.com/eoliphan/spring-statemachine/issues/6).

### Q8–Q9 · Do all directly owned regions completing finish the machine?

The agreed answer is yes for the machine's own regions. Completing all regions of a nested composite can enable an enclosing transition while the machine continues. The [Tasks example](src/reference/asciidoc/sm-examples-tasks.adoc#L16) illustrates this distinction.

**Static inference.** Compare the [guide](src/reference/asciidoc/appendix-concepts.adoc) with the [root wrapper](../spring-statemachine-core/src/main/java/org/springframework/statemachine/config/AbstractStateMachineFactory.java#L247). Model both finish orders, a manual stop and overlapping finishes. Replay each ordering with controlled callbacks. Check for premature or duplicate completion, then observe running status and stop notifications independently. Use a nested composite that continues to an ordinary parent state as a control.

### Q18 · What follows a remembered end state without a history default?

**Q18 agreed.** Use ordinary entry for the completed region. The [guide](src/reference/asciidoc/sm-config.adoc#L329) discusses both fallback and completed regions, but leaves their combination implicit. Restoring a completed snapshot is a separate operation.

**Candidate discrepancy.** [History entry](../spring-statemachine-core/src/main/java/org/springframework/statemachine/state/HistoryPseudoState.java#L65) can return the end state itself. Compare the [guide](src/reference/asciidoc/sm-config.adoc) with actual re-entry for shallow and deep history, with and without a default. Count repeated entry effects. Separately verify that restoring a completed snapshot preserves completion.

## Additional historical evidence and controls

- **Q1, Q5.** [Upstream #190](https://github.com/spring-attic/spring-statemachine/issues/190) supports stopped-state visibility. Commit `247c90ad` describes automatic stopping at an end state. It does not establish intent for a manual stop or an unstarted machine. Include restored end states in both region orders.
- **Q10–Q12.** Commit `84ca0aec` introduced region identifiers and child references for independent persistence. Verify that duplicate local identifiers survive construction before attributing a failure to the reader. The [factory](../spring-statemachine-core/src/main/java/org/springframework/statemachine/config/AbstractStateMachineFactory.java#L195) shares a state map.
- **Q18.** [Upstream #204](https://github.com/spring-attic/spring-statemachine/issues/204) and commit `1adca702` establish the default history feature. Check deep history with one completed nested region and one unfinished sibling. Apply the fallback only where appropriate.
- **Q19–Q21.** Compare history entry before and after exiting the enclosing scope. [SCXML Appendix D](https://www.w3.org/TR/scxml/#AlgorithmforSCXMLInterpretation) describes recording history on exit. This does not specify when a Spring persistence write becomes durable. Reproduce any provisional write on the target revision before attributing an experimental design's behavior to it.

## Questions linked to fork investigations

| Question | Related work | Evidence still needed |
|---|---|---|
| Q3, Q6, Q17 · Can startup overwrite a recovered position or replay work? | [#2](https://github.com/eoliphan/spring-statemachine/issues/2), [#6](https://github.com/eoliphan/spring-statemachine/issues/6), [#12](https://github.com/eoliphan/spring-statemachine/issues/12) | Model acquisition, deferred startup, read failure and retry. Trace writes and actions through a fresh acquisition, including automatic transitions. |
| Q7, Q10–Q12, Q16 · Can each region recover its own configuration? | [#8](https://github.com/eoliphan/spring-statemachine/issues/8), [#16](https://github.com/eoliphan/spring-statemachine/issues/16), [#17](https://github.com/eoliphan/spring-statemachine/issues/17), [#18](https://github.com/eoliphan/spring-statemachine/issues/18) | Compare active leaves, the next event and subsequent history entry. Reverse child order and repeat local identifiers. Separate a reader error from missing identity information. |
| Q19, Q21 · Can a pending entry leak into persisted history? | [#13](https://github.com/eoliphan/spring-statemachine/issues/13), [#14](https://github.com/eoliphan/spring-statemachine/issues/14), [#15](https://github.com/eoliphan/spring-statemachine/issues/15) | Pause parent entry, allow a child write and read independently before and after success, failure or cancellation. Preserve unrelated history and the pre-change veto. Compare handled action errors with aborted entry. |
| Q22–Q24 · Are updates independent? | [#10](https://github.com/eoliphan/spring-statemachine/issues/10), [#19](https://github.com/eoliphan/spring-statemachine/issues/19) | Generate absent, clear and set operations. Check duplicate updates and both orders for distinct owners. Compare against actual writes, including shared records. |
| Q25–Q27 · Legacy compatibility | [#18](https://github.com/eoliphan/spring-statemachine/issues/18) | Compare same-machine updates with reuse across identities. Exercise ambiguous mappings, missing history and explicit clearing separately. |

## History and durable recovery

**Q12, Q19–Q24 and Q43.** An owner can legitimately have unset history. The [runtime writer](../spring-statemachine-core/src/main/java/org/springframework/statemachine/persist/AbstractPersistingStateMachineInterceptor.java#L186) dereferences the local remembered state without the null check used for a child. Reproduce [#7](https://github.com/eoliphan/spring-statemachine/issues/7) with a first save and a populated sibling. Read the record again after a child writes to the same key.

While entry is pending, an independent reader must not recover the provisional target as history. An aborted entry leaves the prior history intact. Once the destination takes effect and persistence succeeds, expect the new history even if an action reported a nonblocking failure. Compare this with the [pre-change write](../spring-statemachine-core/src/main/java/org/springframework/statemachine/persist/AbstractPersistingStateMachineInterceptor.java#L68) and [later history update](../spring-statemachine-core/src/main/java/org/springframework/statemachine/support/AbstractStateMachine.java#L1281). Inspect the saved active position separately. The history rule alone says nothing about whether a pending destination can be recovered as the active position.

Compare a complete snapshot omitting an owner with a partial observation omitting the same owner. The first establishes unset history within its declared scope. The second leaves that owner unchanged. [DefaultStateMachineContext](../spring-statemachine-core/src/main/java/org/springframework/statemachine/support/DefaultStateMachineContext.java#L134) normalizes a missing history map to an empty map, so emptiness alone cannot establish which case applies.

**Veto coverage remains unverified.** The [guide](src/reference/asciidoc/sm-persist.adoc#L31) describes halting a change after a failed write. [The ordinary path](../spring-statemachine-core/src/main/java/org/springframework/statemachine/support/AbstractStateMachine.java#L974) checks the interceptor result, while later calls for a resolved target and individual fork targets ignore the returned boolean. Commit `bd7e0141` explains avoiding writes for transient states. It does not explain ignoring a failed write for the resolved target. Inject the same failure on each path and inspect both live and recovered positions before assuming a uniform veto.

## Legacy snapshots and migration

### Recovery scenarios and expected outcomes

**Q48–Q49 agreed.** An authoritative restore replaces the saved scope. Restoring the same snapshot into fresh and reused instances should produce equivalent results within that scope. Only a partial update to a known logical machine merges with retained information. Resolve unknown scope before treating a legacy record as authoritative.

- **Rollback versus update.** Save with unset history, populate it later, then restore the old record into both a fresh and a reused machine. The [writer](../spring-statemachine-core/src/main/java/org/springframework/statemachine/persist/AbstractStateMachinePersister.java#L81) follows active children and omits unset history. The [reader](../spring-statemachine-core/src/main/java/org/springframework/statemachine/support/AbstractStateMachine.java#L846) only sets history on a match. A reused instance could retain a later value. Also test an inactive branch with remembered grandchildren.
- **Identity.** Repeat with different orders sharing a reusable machine, including equal or missing machine IDs. Compare history, extended state, deferred events and errors. Confirm that omission in an update never transfers data between orders.
- **Q50 agreed.** Restore a legacy record with DRAFT active inside the region that remembers APPROVAL. Expect APPROVAL to remain remembered immediately after restoration. Resume in DRAFT, exit normally without another local transition and re-enter through history. Expect DRAFT. Contrast Q20's control where the restored position lies outside that region.

### Agreed migration principles

**Q25–Q27, refined by Q48–Q49.** Preserve readable snapshots when their meaning is unambiguous. The preservation rule for omitted values applies to partial updates. If ownership, scope or the target remains ambiguous and affects recovery, reject restoration with a diagnostic and preserve the source record.

**Q30–Q32 agreed in [ADR 0002](adr/0002-recoverable-snapshot-migration.md).** [Commit 39ab4a07](https://github.com/spring-attic/spring-statemachine/commit/39ab4a073222d7ebed93a6156f9462e789be44fb) addressed older snapshots without child references. Compare a known rename, a split with enough saved information to select a successor, and a split with insufficient information. Check the next event and history without replaying actions.

Model interruption before and after translation, recovery and durable replacement. Include a retry, an old reader and a competing write. Check that the source survives failed recovery, retries preserve meaning and no newer state is lost. Define what counts as successful recovery for deferred startup before choosing a replacement point. Replay counterexamples with historical serialized fixtures and fresh reads on each applicable store. Stress concurrent access separately from deterministic failure injection.

**Unmatched state risk.** In a flat machine, [reset](../spring-statemachine-core/src/main/java/org/springframework/statemachine/support/AbstractStateMachine.java#L742) can set the machine ID without finding a matching state. The [persister](../spring-statemachine-core/src/main/java/org/springframework/statemachine/persist/AbstractStateMachinePersister.java#L67) then requests startup. Reproduce with an obsolete identifier and check for silent initial entry, writes or retained data. This is a static inference.

## Event results

**Q33–Q35 agreed.** Distinguish receipt, each region's response and the eventual processing outcome. Check the [deferral precedence rules](src/reference/asciidoc/sm-deferevents.adoc) with both region orders. Verify that a deferral alone counts as receipt and that acceptance elsewhere leaves no deferred copy. A nested state's deferral takes precedence over an enclosing transition.

The [legacy boolean calculation](../spring-statemachine-core/src/main/java/org/springframework/statemachine/support/AbstractStateMachine.java#L228) gives false for two accepted results and changes with the order of accepted and denied results. This is a static finding. Reproduce with two regions in both orders and compare the boolean with the individual results. Include one deferral, mixed acceptance and deferral, and a later action failure. Check that an accepted event is not inadvertently submitted twice by a caller that retries on false.

## Deferred event lifetime

**Q36–Q37 agreed.** Ordinary stop and restart, reset and restoration do not carry pending deferred events forward. Compare a reused executor with a fresh machine, including a restart of the same logical machine. Check applications relying on retained events before changing behavior. Ordinary snapshots provide no durable delivery guarantee.

[Upstream #747](https://github.com/spring-attic/spring-statemachine/issues/747) and commit `10f0ec0e` address removal when a deferred event triggers. The [executor](../spring-statemachine-core/src/main/java/org/springframework/statemachine/support/ReactiveStateMachineExecutor.java#L198) removes a matching event. Test recall into a state that neither defers nor handles it, then enter a state that could handle it. The [guide](src/reference/asciidoc/sm-deferevents.adoc#L16) requires consumption or discard on recall. A later replay would contradict that rule. The removal path above requires a trigger match, so reproduce the no-match case. Compare uninterrupted execution, ordinary stop and restart, reset for a different identity and fresh restoration. Distinguish duplicate occurrences from a single occurrence delivered twice.

## Error recovery

**Q51 agreed.** Both applications and the framework can establish a machine error. Configuration validity is independent of the error flag, including during distributed rejoin. Verify that explicitly clearing the flag after a failed child restore cannot enable ordinary processing against incomplete data.

**Q39–Q42 agreed.** An individual processing failure need not block the machine. Ordinary restart preserves a blocking error. A successful reset or restoration clears the prior error only after establishing a valid configuration. Failure preserves diagnostic information. Clearing the block leaves previously reported diagnostics intact without requiring a persistent error log.

The [error setter](../spring-statemachine-core/src/main/java/org/springframework/statemachine/support/AbstractStateMachine.java#L489) maintains one current error per machine. [Reset](../spring-statemachine-core/src/main/java/org/springframework/statemachine/support/AbstractStateMachine.java#L730) leaves it unchanged. [Distributed rejoin](../spring-statemachine-core/src/main/java/org/springframework/statemachine/ensemble/DistributedStateMachine.java#L290) clears it before optional reset. When reset is required, that ordering conflicts with the agreed recovery boundary if reset subsequently fails. Test explicit error clearing after a partial restore. Clearing a flag alone cannot establish a valid configuration. Check callers that use the error as an interlock and model a newer error arriving during recovery. A reset that silently misses its target is not evidence of success.

[Fork #9](https://github.com/eoliphan/spring-statemachine/issues/9) and [upstream #962](https://github.com/spring-attic/spring-statemachine/issues/962) describe a prior machine error blocking event dispatch after reset. Compare ordinary restart, successful reset, failed restoration and explicit error clearing. Observe the error flag, notifications, the next valid event and any new error raised during recovery. Include a reset that fails after one child has already been restored.

### Entry actions and history

**Q43 agreed.** An effective transition makes the destination eligible for history even when an entry action reports failure. A visible destination alone is insufficient. Distinguish a failed action from aborted or cancelled entry by observing whether the transition took effect.

The [guide](src/reference/asciidoc/sm-error-handling.adoc#L75) and [entry error test](../spring-statemachine-core/src/test/java/org/springframework/statemachine/StateMachineErrorTests.java#L517) allow a transition to take effect despite an entry action failure. Repeat with a history owner, a nested machine and parallel regions. Observe the action error, established configuration, next event and next history entry independently. Use an aborted transition as the control.

### Partial restoration and recovery scope

**Q44–Q45 agreed.** If a required child fails to restore, keep the affected machine unavailable for ordinary processing until it has a valid configuration. This does not promise rollback of external effects. Fail the last child, attempt a normal event, retry recovery and inspect the result. Repeat with different child orders. Recover one child separately and verify that unrelated parent and sibling errors survive.

### Error isolation and parent transitions

**Q46–Q47 agreed.** A retained child error is local by default. [Forwarding a notification](../spring-statemachine-core/src/main/java/org/springframework/statemachine/support/StateMachineObjectSupport.java#L404) does not establish a parent error. A healthy parent can still take an eligible recovery transition. The child's error satisfies neither a guard nor a completion requirement.

Compare [regional dispatch](../spring-statemachine-core/src/main/java/org/springframework/statemachine/state/RegionState.java#L109) and [parent fallback](../spring-statemachine-core/src/main/java/org/springframework/statemachine/support/AbstractStateMachine.java#L657) under both execution policies. Check sibling progress, explicit escalation, a false parent guard, nested deferral and the origin of notifications. Repeat with an incomplete whole-machine restoration, where Q44 blocks ordinary processing.

## Interpreting evidence

A model can expose a problematic ordering under stated assumptions. Replay the smallest counterexample against the implementation with controlled scheduling. Stress runs can then explore other schedules. Capture the seed or event trace, revision, observed outcome and remaining uncertainty. A passing stress run alone cannot establish that an ordering is impossible.

For portable persistence cases, [#4](https://github.com/eoliphan/spring-statemachine/issues/4) covers memory, JPA, Redis and MongoDB. Compare an independent read with a newly acquired machine, and confirm the relevant cases actually ran on each backend. [#11](https://github.com/eoliphan/spring-statemachine/issues/11) explores whether deliberately introduced faults can survive the assertions.
