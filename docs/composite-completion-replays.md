# Composite State Completion Verification and Isolated Replays (#58)

This document records the composite-state completion observations for #58 (under parent #26), along with bounded failing replays for each confirmed production discrepancy. All ordinary tests in `CompletionEventTests` stay green without changing production sources under `src/main` and without asserting faulty behavior as expected.

## Scope and target revisions

Keep the unchanged production baseline revision and the test harness revision distinct:

- **Unchanged production baseline revision**: `e8ef0762eac29cd4eabd7891a9d5ba7db4b923c9` (`git diff e8ef0762..HEAD -- '*/src/main/*'` is empty; no production code under `src/main` changed).
- **Test harness revision**: `t3/implement-issue-58` (`CompletionEventTests` in `spring-statemachine-core/src/test/java/org/springframework/statemachine/state/CompletionEventTests.java`).
- **Contract seam**: Public `StateMachine` API built with `StateMachineBuilder`, reactive `sendEvent` with `result.complete()`, `getState().getIds()`, `StateMachineListenerAdapter`, `stateDo`, `stateExit` and triggerless transition actions. Tests do not inspect internal completion listeners.
- **Out of scope**: The activity timeout case (sibling ticket), root completion (#25), completion after a stop (#24), automatic stopping and production repairs.

## Observed results on `e8ef0762`

Every scenario starts in `S1`, enters `S2` on `E1`, defines a triggerless transition `S2 -> S3` with a transition effect counter, and counts parent exits (listener `stateExited` and `stateExit` action), completion transitions and transition effects separately.

| Scenario | Form and policy | Release order | Activity started / runs | Before last prerequisite (active IDs / exits / transitions / effects) | After last prerequisite (active IDs / exits / transitions / effects) | Contract verdict |
| --- | --- | --- | --- | --- | --- | --- |
| `simpleStateWithGatedActivityWaitsUntilActivityCompletes` | Simple state with `stateDo` (control) | Activity gate | `true` / `1` | `[S2]` / `0` / `0` / `0` | `[S3]` / `1` / `1` / `1` | Pass |
| `orthogonalWithoutActivityReleaseFirstRegionThenSecond` | Two regions, no activity (`SEQUENTIAL`) | `E_R1`, then `E_R2` | n/a | `[S2, S201, S211]` then `[S2, S202, S211]` / `0` / `0` / `0` | `[S3]` / `1` / `1` / `1` | Pass |
| `orthogonalWithoutActivityReleaseSecondRegionThenFirst` | Two regions, no activity (`SEQUENTIAL`) | `E_R2`, then `E_R1` | n/a | `[S2, S201, S211]` then `[S2, S201, S212]` / `0` / `0` / `0` | `[S3]` / `1` / `1` / `1` | Pass |
| `orthogonalWithoutActivityReleaseRegionsConcurrently` | Two regions, no activity (`SEQUENTIAL`) | `E_R1` and `E_R2` concurrently | n/a | `[S2, S201, S211]` / `0` / `0` / `0` | `[S3]` / `1` / `1` / `1` | Pass |
| `orthogonalWithoutActivityParallelPolicyWaitsForBothRegions` | Two regions, no activity (`PARALLEL`) | `E_R1`, then `E_R2` | n/a | `[S2, S201, S211]` then `[S2, S202, S211]` / `0` / `0` / `0` | `[S3]` / `1` / `1` / `1` | Pass |
| `submachineWithoutActivityGatedChild` | Single-region submachine, no activity | `E_CHILD` | n/a | `[S3]` / `1` / `1` / `1` (before `E_CHILD`) | `[S3]` / `1` / `1` / `1` | Discrepancy D1 |
| `submachineWithActivityReleaseActivityFirst` | Single-region submachine with `stateDo` | Activity, then `E_CHILD` | `false` / `0` | `[S3]` / `1` / `1` / `1` (before either gate) | `[S3]` / `1` / `1` / `1` | Discrepancy D2 |
| `submachineWithActivityReleaseChildFirst` | Single-region submachine with `stateDo` | `E_CHILD`, then activity | `false` / `0` | `[S3]` / `1` / `1` / `1` (before either gate) | `[S3]` / `1` / `1` / `1` | Discrepancy D2 |
| `submachineWithActivityReleaseConcurrently` | Single-region submachine with `stateDo` | Activity and `E_CHILD` concurrently | `false` / `0` | `[S3]` / `1` / `1` / `1` (before either gate) | `[S3]` / `1` / `1` / `1` | Discrepancy D2 |
| `orthogonalWithActivityReleaseActivityFirst` | Two regions with `stateDo` (`SEQUENTIAL`) | Activity, then `E_R1`, then `E_R2` | `false` / `0` | `[S2, S201, S211]` then `[S2, S202, S211]` / `0` / `0` / `0` | `[S3]` / `1` / `1` / `1` | Discrepancy D3 |
| `orthogonalWithActivityReleaseRegionsFirst` | Two regions with `stateDo` (`SEQUENTIAL`) | `E_R1`, then `E_R2`, then activity | `false` / `0` | `[S3]` / `1` / `1` / `1` (after `E_R2`, before activity) | `[S3]` / `1` / `1` / `1` | Discrepancy D3 |
| `orthogonalWithActivityReleaseActivityAndLastRegionConcurrently` | Two regions with `stateDo` (`SEQUENTIAL`) | `E_R1`, then activity and `E_R2` concurrently | `false` / `0` | `[S2, S202, S211]` / `0` / `0` / `0` (activity never started) | `[S3]` / `1` / `1` / `1` | Discrepancy D3 |

## Confirmed production discrepancies and root causes

### D1: Single-region submachine completes prematurely before its child reaches an end state

When `S2` enters on `E1`, its submachine enters non-end initial child state `S21`. `S21` is a simple state with zero state actions, so `AbstractState.handleCompleteOrEmpty2` (`AbstractState.java:500`) invokes `S21`'s `doOnComplete` listener. `AbstractStateMachine.onInit` (`AbstractStateMachine.java:298`) forwards that call to `getRelayStateMachine().executeTriggerlessTransitions(..., S21)`. In `ReactiveStateMachineExecutor.handleTriggerTrans` (`ReactiveStateMachineExecutor.java:380-387`), `S2.isOrthogonal()` is `false` and `StateMachineUtils.isSubstate(S2, S21)` is `true`, so the filter accepts `S2 -> S3` and exits `S2` before `E_CHILD` ever moves the child to `S22` (`END`).

An additional control with a gated `stateDo` on `S21` confirmed the same path: `S2` remained active while `S21`'s activity ran, then immediately took `S2 -> S3` as soon as `S21`'s activity finished, without `E_CHILD` ever reaching `S22`. Separately, `AbstractState.entry` (`AbstractState.java:251-259`) comments out `.then(handleStateDoOnComplete(context))` on the `submachine != null` completion listener path.

### D2: Single-region submachine drops its configured parent activity and completes prematurely

`AbstractStateMachineFactory.buildMachine` (`AbstractStateMachineFactory.java:608`) constructs `StateMachineState` without passing `stateData.getStateActions()`, and `StateMachineState` defines no constructor parameter for `stateActions`. Both hierarchical `parent("S2")` submachines and explicit `state("S2", submachine)` references produce a `StateMachineState` whose `getStateActions()` collection is empty. The configured parent `stateDo` activity never starts (`activityRuns == 0`). At the same time, entering `S21` triggers the premature completion from D1 before either gate opens.

In addition, `AbstractState.entry` (`AbstractState.java:250-269`) and `AbstractState.scheduleStateActions` (`AbstractState.java:464-496`) subscribe to child completion and state-action completion as separate unjoined streams. Wiring `stateActions` into `StateMachineState` alone will not gate completion on both prerequisites.

### D3: Orthogonal composite state drops its configured parent activity and completes when regions finish

`AbstractStateMachineFactory` (`AbstractStateMachineFactory.java:253`) and `ObjectStateMachineFactory.buildRegionStateInternal` (`ObjectStateMachineFactory.java:118`) construct `RegionState` without passing `stateData.getStateActions()`, and `RegionState` defines no constructor parameter for `stateActions`. The configured parent `stateDo` activity never starts (`activityRuns == 0`). When both child regions reach their end states while the parent activity gate remains closed, `RegionState` immediately takes `S2 -> S3`.

In addition, `AbstractState.entry` (`AbstractState.java:260-269`) subscribes `Flux.fromIterable(regions).flatMap(this::completionStateListenerSink).then(handleStateDoOnComplete(context))` independently from `scheduleStateActions` (`AbstractState.java:464-496`). Wiring `stateActions` into `RegionState` without joining the two prerequisites would allow whichever finishes first to emit a completion event and both together to emit two.

### Compatibility assessment (ADR 0001)

- **Submachine completion timing (D1)**: Existing models that rely on a triggerless transition from a single-region submachine firing on entry into a non-end child state (without an `end` state) would stop leaving early after a repair. Existing models with an `end` state (such as `CompletionEventTests.Config3` and `Config5`) still complete when the child reaches its `end` state once `StateMachineState` dispatches `doOnComplete` on submachine completion.
- **Composite state actions (D2 and D3)**: Existing models that configured `stateDo` on a submachine or orthogonal state currently never run that action. After a repair, that action will execute and delay parent completion until it finishes.

## Bounded failing replays

The committed tests in `CompletionEventTests` stay green without asserting premature completion or dropped activities as expected. To reproduce D1, D2 and D3 against production baseline `e8ef0762`, apply the replay assertions below in `CompletionEventTests.java` (from `t3/implement-issue-58`, where `src/main` is identical to `e8ef0762`) and run the focused command:

```sh
./gradlew --no-parallel :spring-statemachine-core:test \
  --tests 'org.springframework.statemachine.state.CompletionEventTests.submachineWithoutActivityGatedChild' \
  --tests 'org.springframework.statemachine.state.CompletionEventTests.submachineWithActivityReleaseActivityFirst' \
  --tests 'org.springframework.statemachine.state.CompletionEventTests.submachineWithActivityReleaseChildFirst' \
  --tests 'org.springframework.statemachine.state.CompletionEventTests.submachineWithActivityReleaseConcurrently' \
  --tests 'org.springframework.statemachine.state.CompletionEventTests.orthogonalWithActivityReleaseActivityFirst' \
  --tests 'org.springframework.statemachine.state.CompletionEventTests.orthogonalWithActivityReleaseRegionsFirst' \
  --tests 'org.springframework.statemachine.state.CompletionEventTests.orthogonalWithActivityReleaseActivityAndLastRegionConcurrently' \
  --rerun
```

### Replay 1 (D1): Submachine without activity completes before `E_CHILD`

In `CompletionEventTests.submachineWithoutActivityGatedChild`, add this assertion immediately after `sendAndCompleteBounded(machine, "E1");`:

```java
assertActiveParentWithoutCompletion(machine, observer, List.of("S2", "S21"));
```

Observed failure on `e8ef0762`:

```text
java.lang.AssertionError:
Expecting actual:
  ["S3"]
to contain exactly in any order:
  ["S2", "S21"]
```

### Replay 2 (D2): Submachine with parent activity drops `stateDo` and exits before either gate opens

In `submachineWithActivityReleaseActivityFirst`, `submachineWithActivityReleaseChildFirst` and `submachineWithActivityReleaseConcurrently`, replace `boolean activityStarted = activity.awaitStarted(ACTIVITY_PROBE_WAIT);` with:

```java
boolean activityStarted = activity.awaitStarted(BOUNDED_WAIT);
assertThat(activityStarted).as("parent stateDo activity must start on entering S2").isTrue();
assertActiveParentWithoutCompletion(machine, observer, List.of("S2", "S21"));
```

Observed failure on `e8ef0762` (all three release orders fail):

```text
org.opentest4j.AssertionFailedError: [parent stateDo activity must start on entering S2]
Expecting value to be true but was false
```

### Replay 3 (D3): Orthogonal state with parent activity drops `stateDo` and completes before activity finishes

1. In `orthogonalWithActivityReleaseActivityFirst` and `orthogonalWithActivityReleaseActivityAndLastRegionConcurrently`, replace `boolean activityStarted = activity.awaitStarted(ACTIVITY_PROBE_WAIT);` with:

```java
boolean activityStarted = activity.awaitStarted(BOUNDED_WAIT);
assertThat(activityStarted).as("parent stateDo activity must start on entering S2").isTrue();
```

Observed failure on `e8ef0762` (both orders fail):

```text
org.opentest4j.AssertionFailedError: [parent stateDo activity must start on entering S2]
Expecting value to be true but was false
```

2. In `orthogonalWithActivityReleaseRegionsFirst`, add this assertion immediately after `sendAndCompleteBounded(machine, "E_R2");` (while the parent activity gate is still closed):

```java
assertActiveParentWithoutCompletion(machine, observer, List.of("S2", "S202", "S212"));
```

Observed failure on `e8ef0762`:

```text
java.lang.AssertionError:
Expecting actual:
  ["S3"]
to contain exactly in any order:
  ["S2", "S202", "S212"]
```

## Verification commands, fresh results and skips

- **Target production revision**: `e8ef0762eac29cd4eabd7891a9d5ba7db4b923c9` (zero changes under `src/main`).
- **Focused command**:

```sh
./gradlew --no-parallel :spring-statemachine-core:test --tests 'org.springframework.statemachine.state.CompletionEventTests' --rerun
```

- **Focused result**: `19` tests run, `19` passed, `0` failed, `0` errors, `0` skipped.
- **Core suite command**:

```sh
./gradlew --no-parallel :spring-statemachine-core:test --rerun
```

- **Core suite result**: `556` tests run, `553` passed, `0` failed, `0` errors, `3` skipped.
- **Skip explanations**:
  1. `org.springframework.statemachine.action.StateDoActivityActionTests.testStateDoActionNotCancelledWithConfigTimeout()`: pre-existing `@Disabled("This test fails intermittently")`; activity timeout handling is explicitly out of scope for #58 (tracked in the sibling timeout ticket under #26).
  2. `org.springframework.statemachine.security.ActionSecurityTests.testActionExecutionAllowed()`: pre-existing class-level `@Disabled("TODO: REACTOR rethink security things")`; out of scope for #58.
  3. `org.springframework.statemachine.security.ActionSecurityTests.testActionExecutionDenied()`: pre-existing class-level `@Disabled("TODO: REACTOR rethink security things")`; out of scope for #58.
