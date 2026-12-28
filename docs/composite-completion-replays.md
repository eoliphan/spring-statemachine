# Composite State Completion Verification and Isolated Replays (#58)

This document records the composite-state completion verification results for #58 (under parent #26), along with isolated, executable failing replays for each confirmed production discrepancy. Production sources under `src/main` remain unchanged.

## Status after #104

The text below records the verification at `e8ef0762`. It stays as written, including the counts, the commands and the statement that production sources were unchanged.

#104 repairs D1 in `ReactiveStateMachineExecutor`. With the default `CHILD` policy, a transition without a trigger leaves a state with one nested machine only when that nested machine is in its end state. The repair does not change `AbstractState.entry`. `submachineWithoutActivityWaitsForChildEndState` no longer carries `@Tag("discrepancy-replay")` and runs in the ordinary suite. `SubmachineCompletionTests` covers the repair in more detail.

On the revision that contains the repair, `CompletionEventTests` has `13` ordinary tests, all passing, and `7` tagged replay tests. The isolated replay command runs the `7` tagged tests, and all `7` still fail (D2 and D3, tracked in #103). The reference guide describes the new rule and the compatibility impact in `sm-config.adoc` and `whatsnew.adoc`.

## Scope and target revisions

Keep the unchanged production baseline revision and the test harness revision distinct:

- **Unchanged production baseline revision**: `e8ef0762eac29cd4eabd7891a9d5ba7db4b923c9` (`git diff e8ef0762..HEAD -- '*/src/main/*'` is empty; no production code under `src/main` changed).
- **Test harness revision**: `t3/implement-issue-58` (`CompletionEventTests` in `spring-statemachine-core/src/test/java/org/springframework/statemachine/state/CompletionEventTests.java` and tag exclusion in `spring-statemachine-core/spring-statemachine-core.gradle`).
- **Contract seam**: Public `StateMachine` API built with `StateMachineBuilder`, reactive `sendEvent` with `result.complete()` and required `ResultType.ACCEPTED`, `getState().getIds()`, `StateMachineListenerAdapter`, gated `stateDo` actions distinguishing explicit release from timeout expiry and interruption, `stateExit` actions and triggerless transition actions. Tests do not inspect internal completion listeners.
- **Isolation mechanism**: Strict contract tests that expose confirmed production discrepancies carry `@Tag("discrepancy-replay")`. `spring-statemachine-core.gradle` excludes `discrepancy-replay` from ordinary test selection unless `statemachineIncludeTags` explicitly includes `discrepancy-replay`. Ordinary test runs execute only passing contract cases with zero skips and zero weak probes; the isolated replay command executes all eight strict discrepancy cases directly without editing source files.
- **Out of scope**: The activity timeout case (sibling ticket), root completion (#25), completion after a stop (#24), automatic stopping and production repairs.

## Verification matrix on `e8ef0762`

`orthogonalWithActivityReleaseRegionsFirstPrematureExitDiagnostic` stops before the final release, so it has no ordering or post-final check. Every other scenario starts in `S1`, enters `S2` on an accepted `E1`, defines a triggerless transition `S2 -> S3` with a transition effect counter, counts parent exits (`stateExited` listener callback and `stateExit` action), the `transitionStarted` and `transition` callbacks of the completion transition and its effects separately, checks bounded pre-final stability (`350 ms`), requires every part of the completion to come after every prerequisite in serial and concurrent releases, and checks bounded post-final count stability (`400 ms`).

A child prerequisite is recorded by the entry action of the child's end state. An activity records its own end. Both are recorded when they happen, not when the test asks for them.

### Ordinary suite cases (pass on `e8ef0762`)

| Test method | Form and policy | Release order | Verdict on `e8ef0762` |
| --- | --- | --- | --- |
| `simpleStateWithGatedActivityWaitsUntilActivityCompletes` | Simple state with gated `stateDo` (control) | Explicit activity gate release | Pass |
| `orthogonalWithoutActivityReleaseFirstRegionThenSecond` | Two regions, no activity (`SEQUENTIAL`) | `E_R1`, then `E_R2` | Pass |
| `orthogonalWithoutActivityReleaseSecondRegionThenFirst` | Two regions, no activity (`SEQUENTIAL`) | `E_R2`, then `E_R1` | Pass |
| `orthogonalWithoutActivityReleaseRegionsConcurrently` | Two regions, no activity (`SEQUENTIAL`) | `E_R1` and `E_R2` concurrently | Pass |
| `orthogonalWithoutActivityParallelPolicyWaitsForBothRegions` | Two regions, no activity (`PARALLEL`) | `E_R1`, then `E_R2` | Pass |

Seven pre-existing tests in `CompletionEventTests` remain unchanged and pass (`12` ordinary tests total, `0` skipped).

### Isolated strict replay cases (`@Tag("discrepancy-replay")`, fail on `e8ef0762`)

| Test method | Discrepancy | Form and release order | Observed failure on `e8ef0762` |
| --- | --- | --- | --- |
| `submachineWithoutActivityWaitsForChildEndState` | D1 | Single-region submachine, no activity (`E_CHILD`) | `AssertionError`: actual `["S3"]`, expected `["S2", "S21"]` before `E_CHILD` |
| `submachineWithActivityReleaseActivityFirst` | D2 | Single-region submachine with `stateDo` (activity, then `E_CHILD`) | `AssertionFailedError`: `[parent stateDo activity must start on entering submachine state S2]` expected `true`, was `false` |
| `submachineWithActivityReleaseChildFirst` | D2 | Single-region submachine with `stateDo` (`E_CHILD`, then activity) | `AssertionFailedError`: `[parent stateDo activity must start on entering submachine state S2]` expected `true`, was `false` |
| `submachineWithActivityReleaseConcurrently` | D2 | Single-region submachine with `stateDo` (activity and `E_CHILD` concurrently) | `AssertionFailedError`: `[parent stateDo activity must start on entering submachine state S2]` expected `true`, was `false` |
| `orthogonalWithActivityReleaseActivityFirst` | D3 | Two regions with `stateDo` (activity, then `E_R1`, then `E_R2`) | `AssertionFailedError`: `[parent stateDo activity must start on entering orthogonal state S2]` expected `true`, was `false` |
| `orthogonalWithActivityReleaseRegionsFirst` | D3 | Two regions with `stateDo` (`E_R1`, then `E_R2`, then activity) | `AssertionFailedError`: `[parent stateDo activity must start on entering orthogonal state S2]` expected `true`, was `false` |
| `orthogonalWithActivityReleaseRegionsFirstPrematureExitDiagnostic` | D3 | Two regions with `stateDo` (`E_R1`, then `E_R2` with activity gate closed) | `AssertionError`: actual `["S3"]`, expected `["S2", "S202", "S212"]` after `E_R2` |
| `orthogonalWithActivityReleaseActivityAndLastRegionConcurrently` | D3 | Two regions with `stateDo` (`E_R1`, then activity and `E_R2` concurrently) | `AssertionFailedError`: `[parent stateDo activity must start on entering orthogonal state S2]` expected `true`, was `false` |

## Confirmed production discrepancies and root causes

### D1: Single-region submachine completes prematurely before its child reaches an end state

When `S2` enters on `E1`, its submachine enters non-end initial child state `S21`. `S21` is a simple state with zero state actions, so `AbstractState.handleCompleteOrEmpty2` (`AbstractState.java:500`) invokes `S21`'s `doOnComplete` listener. `AbstractStateMachine.onInit` (`AbstractStateMachine.java:298`) forwards that call to `getRelayStateMachine().executeTriggerlessTransitions(..., S21)`. In `ReactiveStateMachineExecutor.handleTriggerTrans` (`ReactiveStateMachineExecutor.java:380-387`), `S2.isOrthogonal()` is `false` and `StateMachineUtils.isSubstate(S2, S21)` is `true`, so the filter accepts `S2 -> S3` and exits `S2` before `E_CHILD` moves the child to `S22` (`END`).

Separately, `AbstractState.entry` (`AbstractState.java:251-259`) comments out `.then(handleStateDoOnComplete(context))` on the `submachine != null` completion listener path.

### D2: Single-region submachine drops its configured parent activity and completes prematurely

`AbstractStateMachineFactory.buildMachine` (`AbstractStateMachineFactory.java:608`) constructs `StateMachineState` without passing `stateData.getStateActions()`, and `StateMachineState` defines no constructor parameter for `stateActions`. Both hierarchical `parent("S2")` submachines and explicit `state("S2", submachine)` references produce a `StateMachineState` whose `getStateActions()` collection is empty. The configured parent `stateDo` activity never starts. At the same time, entering `S21` triggers the premature completion from D1 before either gate opens.

In addition, `AbstractState.entry` (`AbstractState.java:250-269`) and `AbstractState.scheduleStateActions` (`AbstractState.java:464-496`) subscribe to child completion and state-action completion as separate unjoined streams. The strict D2 replays check startup, pre-release active `["S2", "S21"]`, both intermediate serial boundaries (`["S2", "S21"]` after activity return in activity-first; `["S2", "S22"]` after accepted `E_CHILD` while activity stays held in child-first), normal activity return (`Outcome.RELEASED`, `runs == 1`) and final ordered single completion.

### D3: Orthogonal composite state drops its configured parent activity and completes when regions finish

`AbstractStateMachineFactory` (`AbstractStateMachineFactory.java:253`) and `ObjectStateMachineFactory.buildRegionStateInternal` (`ObjectStateMachineFactory.java:118`) construct `RegionState` without passing `stateData.getStateActions()`, and `RegionState` defines no constructor parameter for `stateActions`. The configured parent `stateDo` activity never starts. When both child regions reach their end states while the parent activity gate stays closed, `RegionState` immediately takes `S2 -> S3`.

In addition, `AbstractState.entry` (`AbstractState.java:260-269`) subscribes `Flux.fromIterable(regions).flatMap(this::completionStateListenerSink).then(handleStateDoOnComplete(context))` independently from `scheduleStateActions` (`AbstractState.java:464-496`). The strict D3 replays enforce mandatory startup before `E_R1`, bounded settlement after activity return and after each non-final region, normal activity return and ordered single completion; `orthogonalWithActivityReleaseRegionsFirstPrematureExitDiagnostic` separately demonstrates the premature exit to `["S3"]` after `E_R2` with the activity gate still closed.

D1 is tracked in #104. D2 and D3 are tracked in #103. The owner chose the compatible behavior in both tickets on 2026-12-26.

### Compatibility assessment (ADR 0001)

- **Submachine completion timing (D1)**: Existing models that rely on a triggerless transition from a single-region submachine firing on entry into a non-end child state (without an `end` state) would stop leaving early after a repair. Existing models with an `end` state (such as `CompletionEventTests.Config3` and `Config5`) still complete when the child reaches its `end` state once `StateMachineState` dispatches `doOnComplete` on submachine completion.
- **Composite state actions (D2 and D3)**: Existing models that configured `stateDo` on a submachine or orthogonal state currently never run that action. After a repair, that action will execute and delay parent completion until it finishes.

## Verification commands, fresh results and skips

- **Target production revision**: `e8ef0762eac29cd4eabd7891a9d5ba7db4b923c9` (zero changes under `src/main`).
- **Focused ordinary command**:

```sh
./gradlew --no-parallel :spring-statemachine-core:test --tests 'org.springframework.statemachine.state.CompletionEventTests' --rerun
```

- **Focused ordinary result**: `12` tests run, `12` passed, `0` failed, `0` errors, `0` skipped.
- **Isolated failing replay command**:

```sh
./gradlew --no-parallel :spring-statemachine-core:test -PstatemachineIncludeTags=discrepancy-replay --tests 'org.springframework.statemachine.state.CompletionEventTests' --rerun
```

- **Isolated failing replay result**: `8` tests run, `0` passed, `8` failed, `0` errors, `0` skipped.
- **Core suite command**:

```sh
./gradlew --no-parallel :spring-statemachine-core:test --rerun
```

- **Core suite result**: `549` tests run, `546` passed, `0` failed, `0` errors, `3` skipped.
- **Skip explanations**:
  1. `org.springframework.statemachine.action.StateDoActivityActionTests.testStateDoActionNotCancelledWithConfigTimeout()`: pre-existing `@Disabled("This test fails intermittently")`; activity timeout handling is explicitly out of scope for #58 (tracked in the sibling timeout ticket under #26).
  2. `org.springframework.statemachine.security.ActionSecurityTests.testActionExecutionAllowed()`: pre-existing class-level `@Disabled("TODO: REACTOR rethink security things")`; out of scope for #58.
  3. `org.springframework.statemachine.security.ActionSecurityTests.testActionExecutionDenied()`: pre-existing class-level `@Disabled("TODO: REACTOR rethink security things")`; out of scope for #58.

## Planted faults

Each fault was planted alone in `AbstractState` or `AbstractStateMachine` in an isolated copy, with the focused ordinary command.

| Fault | Result |
| --- | --- |
| The parent completes after the first region ends | `4` of `12` failed, including the concurrent release |
| The state completes before its activity runs | `2` of `12` failed |
| The parent transition starts after the first region ends, and its effect waits for the second region | `5` of `12` failed, including all four new two-region tests |
