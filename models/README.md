# Acquisition and history experiments

Run from the repository root with Quint 0.32.0 and Node. Unless a section says otherwise, these are sampled traces of small protocols. They establish neither exhaustive coverage nor Java correctness.

## Acquisition and reset (#12)

```sh
quint typecheck models/lifecycle.qnt
quint run models/lifecycle.qnt --backend=typescript --seed=42 --max-samples=100 --max-steps=10 --verbosity=1 --invariant=safe --witnesses ready retried fresh restored intermediate finished
```

One client acquires one key. A read misses (0) or finds position 2. At most one read fails before a successful retry. The caller always starts once ready. Each enabled step runs without delay. Startup on a miss writes 1. Restoration traverses 2 → 3 → 4 with a counted action on the first edge. Done means the chain has settled, independent of lifecycle status. Five steps suffice even with retry. We count only initialization writes. Ordinary transition persistence, write failures, concurrent callers, cycles, guards, cancellation and scheduler starvation are outside this experiment.

A local run reached 41 fresh starts and 59 completed chains, including 47 retries across both paths. No sampled violation. The following controls should each exit with an invariant violation.

```sh
quint run models/lifecycle.qnt --backend=typescript --seed=42 --max-samples=100 --max-steps=6 --step=overwriteStep --invariant=protectedRecord
quint run models/lifecycle.qnt --backend=typescript --seed=42 --max-samples=100 --max-steps=6 --step=repeatStep --invariant=once
```

- #2 overwrites saved 2 with 1 before reading it. Compare factory startup in DefaultStateMachineService.acquireStateMachine with StateMachineServicePersistenceTests and AcquisitionContract.reacquireRestoresBeforeAutoStart.
- #6 selects the first edge twice while active at 3. The saved source represents the stale stopped position in AbstractStateMachine.getState. Compare StateMachineResetTriggerlessTests.resetReactivelyToTriggerlessChainEndingInEndStateRunsActionOnce. The model abstracts away how the stale read arises.

## Publishing history (#14)

```sh
quint typecheck models/history.qnt
quint run models/history.qnt --backend=typescript --max-steps=4 --max-samples=100 --seed=42 --verbosity=1 --invariant=safe --witnesses before after failed cancelled rejected unsaved
```

One child may write before or after its parent settles. Both replace the same record atomically. A failed pre-change write vetoes entry. A pending save retains the old history. Successful settlement publishes the new history, preserving the sibling. Abort or cancellation leaves the previous value. Failure of the final save after live success leaves a recovery gap. A crash before publication has the same risk. The model assumes a failed write leaves storage intact. There is no transaction spanning callbacks, readers and actions.

All six witnesses occurred in 100 traces. Repeat the run with one additional option per experiment. Each should violate safe.

| Option | What a fresh reader sees |
| --- | --- |
| `--step=leakStep` | New history while entry can still abort |
| `--step=staleStep` | Old history after an early child save and successful entry without a final update |
| `--step=eraseStep` | Missing S2 → S22 after child replacement |

Only the sibling loss has been reproduced here in Java. The other two are design counterexamples. Gate parent completion in Java, inspect the record during entry, then release, fail or cancel the parent. Check history separately from the saved active position. Verify veto on each transition path. Concurrent writers, ambiguous owners, partial storage failures and the implementation of final publication remain open.

## Dispatch of an accepted event (#78)

```sh
quint typecheck models/deferral.qnt
quint test models/deferral_test.qnt
quint verify models/deferral.qnt --inductive-invariant=inductive --invariants actsAtMostOnce keptUntilResolved noReplayAfterPeerAcceptance noCopyAfterPeerAcceptance
```

Two parallel regions receive two events with equal content. Receipt, queueing, dispatch, effect and recall are separate steps, and a region can change state between them. The third command needs Java. It proves the four properties for `step` at every depth of this model. It took 12 seconds.

`step` is the proposed rule. It has two cases:

- A region defers the event on receipt. Its copy gives way to any region that accepts the event, even if that region later discards it.
- A region accepts the event and keeps it at dispatch. Its copy gives way only to a region that acts on its own acceptance. It waits until every other region has finished with the event.

If both regions keep the event, each answers it once.

| Option for `quint verify --max-steps=8` | Result |
| --- | --- |
| `--step=todayStep --invariant=keptUntilResolved` | Fails: the region drops an event that it had to keep. |
| `--step=localStep --invariant=noReplayAfterPeerAcceptance` | Fails: a kept copy acts although another region took the event over. |
| `--step=unclaimedStep --invariant=actsAtMostOnce` | Fails: repeated recall items act twice, as before #41. |
| `--step=lateStep --invariants actsAtMostOnce keptUntilResolved noReplayAfterPeerAcceptance` | No violation in 8 steps (about 7 minutes). The first three properties do not need removal of the copy in the same step. |

The shortest `localStep` failure starts from a region that only defers on receipt. `localRepairReplaysAfterPeerTest` has the case that the local repair adds, where both regions accept first.

`deferral_test.qnt` has exact schedules to replay in Java. The model leaves out timers, saving, restarts, errors, guards, nested deferral and queue order. It also leaves out the discard of a recalled event that the new state does not handle. It allows a recall without a new accepted event. It assumes that a region handles one queue item at a time. It does not show that an event eventually acts, and it does not establish Java correctness.

`deferral.fm-claim.json` records the checked model hash, the properties and the verdict.

## Cost and recommendation

Local lifecycle typechecking and simulation each took about 0.35 seconds with the CLI installed. Installation and tool upgrades would add CI cost. Keep these experiments manual while comparing traces with Java tests. Revisit the bounds, witnesses and negative controls when changing callback order or retry rules. No build dependency or CI gate is required.
