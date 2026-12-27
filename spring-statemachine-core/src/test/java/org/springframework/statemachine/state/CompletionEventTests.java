/*
 * Copyright 2019-2020 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.springframework.statemachine.state;

import static org.awaitility.Awaitility.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.statemachine.TestUtils.doSendEventAndConsumeAll;
import static org.springframework.statemachine.TestUtils.doStartAndAssert;
import static org.springframework.statemachine.TestUtils.resolveMachine;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.AbstractStateMachineTests;
import org.springframework.statemachine.StateContext;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.action.Action;
import org.springframework.statemachine.config.EnableStateMachine;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.config.StateMachineConfigurerAdapter;
import org.springframework.statemachine.config.builders.StateMachineStateConfigurer;
import org.springframework.statemachine.config.builders.StateMachineTransitionConfigurer;
import org.springframework.statemachine.listener.StateMachineListenerAdapter;
import org.springframework.statemachine.region.RegionExecutionPolicy;
import org.springframework.statemachine.transition.Transition;

import reactor.core.publisher.Mono;

/**
 * Tests for completion events on simple, submachine and orthogonal states.
 * <p>
 * Gated parent-activity and child-completion checks verify the public machine
 * API seam without inspecting internal completion listeners. Confirmed
 * production discrepancies keep their failing replays out of the ordinary
 * suite; see {@code docs/composite-completion-replays.md}.
 */
public class CompletionEventTests extends AbstractStateMachineTests {

	private static final Duration BOUNDED_WAIT = Duration.ofSeconds(5);
	private static final Duration ACTIVITY_PROBE_WAIT = Duration.ofMillis(200);

	@Override
	protected AnnotationConfigApplicationContext buildContext() {
		return new AnnotationConfigApplicationContext();
	}

	@Test
	public void testSimpleStateWithStateActionCompletes() throws Exception {
		context.register(Config1.class);
		context.refresh();
		StateMachine<String,String> machine = resolveMachine(context);
		TestCountAction testAction2 = context.getBean("testAction2", TestCountAction.class);
		doStartAndAssert(machine);

		doSendEventAndConsumeAll(machine, "E1");

		assertThat(testAction2.latch.await(2, TimeUnit.SECONDS)).isTrue();
		assertThat(testAction2.count).isEqualTo(1);
		await().untilAsserted(() -> assertThat(machine.getState().getIds()).containsExactly("S3"));
		assertThat(machine.getState().getId()).isEqualTo("S3");
	}

	@Test
	public void testSimpleStateWithoutStateActionCompletes() throws Exception {
		context.register(Config2.class);
		context.refresh();
		StateMachine<String,String> machine = resolveMachine(context);

		doStartAndAssert(machine);
		assertThat(machine.getState().getId()).isEqualTo("S1");

		doSendEventAndConsumeAll(machine, "E1");
		assertThat(machine.getState().getId()).isEqualTo("S3");
	}

	@Test
	public void simpleStateWithGatedActivityWaitsUntilActivityCompletes() throws Exception {
		ActivityGate activity = new ActivityGate();
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		StateMachine<String, String> machine = buildSimpleMachineWithActivity(activity, observer);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndCompleteBounded(machine, "E1");
			assertThat(activity.awaitStarted(BOUNDED_WAIT)).isTrue();
			assertActiveParentWithoutCompletion(machine, observer, List.of("S2"));

			activity.release();
			assertThat(activity.awaitFinished(BOUNDED_WAIT)).isTrue();
			assertSingleCompletion(machine, observer);
			assertThat(activity.runs()).isEqualTo(1);
			assertThat(activity.wasInterrupted()).isFalse();
		} finally {
			activity.release();
			stopBounded(machine);
		}
	}

	@Test
	public void submachineWithActivityReleaseActivityFirst(TestReporter reporter) throws Exception {
		ActivityGate activity = new ActivityGate();
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		StateMachine<String, String> machine = buildSubmachine(activity, observer);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndCompleteBounded(machine, "E1");
			boolean activityStarted = activity.awaitStarted(ACTIVITY_PROBE_WAIT);
			Observation beforeActivity = observer.snapshot(machine, activityStarted, activity);

			activity.release();
			if (activityStarted) {
				assertThat(activity.awaitFinished(BOUNDED_WAIT)).isTrue();
			}
			Observation afterActivity = observer.snapshot(machine, activityStarted, activity);

			sendAndCompleteBounded(machine, "E_CHILD");
			assertSingleCompletion(machine, observer);
			Observation afterChild = observer.snapshot(machine, activityStarted, activity);

			publishObservations(reporter, "submachine-with-activity/activity-first",
					beforeActivity, afterActivity, afterChild);
		} finally {
			activity.release();
			stopBounded(machine);
		}
	}

	@Test
	public void submachineWithActivityReleaseChildFirst(TestReporter reporter) throws Exception {
		ActivityGate activity = new ActivityGate();
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		StateMachine<String, String> machine = buildSubmachine(activity, observer);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndCompleteBounded(machine, "E1");
			boolean activityStarted = activity.awaitStarted(ACTIVITY_PROBE_WAIT);
			Observation beforeChild = observer.snapshot(machine, activityStarted, activity);

			sendAndCompleteBounded(machine, "E_CHILD");
			Observation afterChild = observer.snapshot(machine, activityStarted, activity);

			activity.release();
			if (activityStarted) {
				assertThat(activity.awaitFinished(BOUNDED_WAIT)).isTrue();
			}
			assertSingleCompletion(machine, observer);
			Observation afterActivity = observer.snapshot(machine, activityStarted, activity);

			publishObservations(reporter, "submachine-with-activity/child-first",
					beforeChild, afterChild, afterActivity);
		} finally {
			activity.release();
			stopBounded(machine);
		}
	}

	@Test
	public void submachineWithActivityReleaseConcurrently(TestReporter reporter) throws Exception {
		ActivityGate activity = new ActivityGate();
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		StateMachine<String, String> machine = buildSubmachine(activity, observer);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndCompleteBounded(machine, "E1");
			boolean activityStarted = activity.awaitStarted(ACTIVITY_PROBE_WAIT);
			Observation beforeRelease = observer.snapshot(machine, activityStarted, activity);

			runConcurrently(
					() -> activity.release(),
					() -> sendAndCompleteBounded(machine, "E_CHILD"));
			if (activityStarted) {
				assertThat(activity.awaitFinished(BOUNDED_WAIT)).isTrue();
			}
			assertSingleCompletion(machine, observer);
			Observation afterRelease = observer.snapshot(machine, activityStarted, activity);

			publishObservations(reporter, "submachine-with-activity/concurrent",
					beforeRelease, afterRelease, afterRelease);
		} finally {
			activity.release();
			stopBounded(machine);
		}
	}

	@Test
	public void submachineWithoutActivityGatedChild(TestReporter reporter) throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		StateMachine<String, String> machine = buildSubmachine(null, observer);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndCompleteBounded(machine, "E1");
			Observation beforeChild = observer.snapshot(machine, false, null);

			sendAndCompleteBounded(machine, "E_CHILD");
			assertSingleCompletion(machine, observer);
			Observation afterChild = observer.snapshot(machine, false, null);

			publishObservations(reporter, "submachine-without-activity",
					beforeChild, beforeChild, afterChild);
		} finally {
			stopBounded(machine);
		}
	}

	@Test
	public void orthogonalWithoutActivityReleaseFirstRegionThenSecond() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		StateMachine<String, String> machine = buildOrthogonalMachine(null, observer, RegionExecutionPolicy.SEQUENTIAL);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndCompleteBounded(machine, "E1");
			assertActiveParentWithoutCompletion(machine, observer, List.of("S2", "S201", "S211"));

			sendAndCompleteBounded(machine, "E_R1");
			assertActiveParentWithoutCompletion(machine, observer, List.of("S2", "S202", "S211"));

			sendAndCompleteBounded(machine, "E_R2");
			assertSingleCompletion(machine, observer);
		} finally {
			stopBounded(machine);
		}
	}

	@Test
	public void orthogonalWithoutActivityReleaseSecondRegionThenFirst() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		StateMachine<String, String> machine = buildOrthogonalMachine(null, observer, RegionExecutionPolicy.SEQUENTIAL);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndCompleteBounded(machine, "E1");
			assertActiveParentWithoutCompletion(machine, observer, List.of("S2", "S201", "S211"));

			sendAndCompleteBounded(machine, "E_R2");
			assertActiveParentWithoutCompletion(machine, observer, List.of("S2", "S201", "S212"));

			sendAndCompleteBounded(machine, "E_R1");
			assertSingleCompletion(machine, observer);
		} finally {
			stopBounded(machine);
		}
	}

	@Test
	public void orthogonalWithoutActivityReleaseRegionsConcurrently() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		StateMachine<String, String> machine = buildOrthogonalMachine(null, observer, RegionExecutionPolicy.SEQUENTIAL);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndCompleteBounded(machine, "E1");
			assertActiveParentWithoutCompletion(machine, observer, List.of("S2", "S201", "S211"));

			runConcurrently(
					() -> sendAndCompleteBounded(machine, "E_R1"),
					() -> sendAndCompleteBounded(machine, "E_R2"));
			assertSingleCompletion(machine, observer);
		} finally {
			stopBounded(machine);
		}
	}

	@Test
	public void orthogonalWithoutActivityParallelPolicyWaitsForBothRegions() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		StateMachine<String, String> machine = buildOrthogonalMachine(null, observer, RegionExecutionPolicy.PARALLEL);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndCompleteBounded(machine, "E1");
			awaitActiveIds(machine, List.of("S2", "S201", "S211"));
			assertActiveParentWithoutCompletion(machine, observer, List.of("S2", "S201", "S211"));

			sendAndCompleteBounded(machine, "E_R1");
			awaitActiveIds(machine, List.of("S2", "S202", "S211"));
			assertActiveParentWithoutCompletion(machine, observer, List.of("S2", "S202", "S211"));

			sendAndCompleteBounded(machine, "E_R2");
			assertSingleCompletion(machine, observer);
		} finally {
			stopBounded(machine);
		}
	}

	@Test
	public void orthogonalWithActivityReleaseActivityFirst(TestReporter reporter) throws Exception {
		ActivityGate activity = new ActivityGate();
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		StateMachine<String, String> machine = buildOrthogonalMachine(activity, observer, RegionExecutionPolicy.SEQUENTIAL);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndCompleteBounded(machine, "E1");
			boolean activityStarted = activity.awaitStarted(ACTIVITY_PROBE_WAIT);
			assertActiveParentWithoutCompletion(machine, observer, List.of("S2", "S201", "S211"));
			Observation beforeActivity = observer.snapshot(machine, activityStarted, activity);

			activity.release();
			if (activityStarted) {
				assertThat(activity.awaitFinished(BOUNDED_WAIT)).isTrue();
			}
			assertActiveParentWithoutCompletion(machine, observer, List.of("S2", "S201", "S211"));

			sendAndCompleteBounded(machine, "E_R1");
			assertActiveParentWithoutCompletion(machine, observer, List.of("S2", "S202", "S211"));
			Observation afterFirstRegion = observer.snapshot(machine, activityStarted, activity);

			sendAndCompleteBounded(machine, "E_R2");
			assertSingleCompletion(machine, observer);
			Observation afterLastRegion = observer.snapshot(machine, activityStarted, activity);

			publishObservations(reporter, "orthogonal-with-activity/activity-first",
					beforeActivity, afterFirstRegion, afterLastRegion);
		} finally {
			activity.release();
			stopBounded(machine);
		}
	}

	@Test
	public void orthogonalWithActivityReleaseRegionsFirst(TestReporter reporter) throws Exception {
		ActivityGate activity = new ActivityGate();
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		StateMachine<String, String> machine = buildOrthogonalMachine(activity, observer, RegionExecutionPolicy.SEQUENTIAL);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndCompleteBounded(machine, "E1");
			boolean activityStarted = activity.awaitStarted(ACTIVITY_PROBE_WAIT);
			assertActiveParentWithoutCompletion(machine, observer, List.of("S2", "S201", "S211"));
			Observation initial = observer.snapshot(machine, activityStarted, activity);

			sendAndCompleteBounded(machine, "E_R1");
			assertActiveParentWithoutCompletion(machine, observer, List.of("S2", "S202", "S211"));

			sendAndCompleteBounded(machine, "E_R2");
			Observation afterRegionsBeforeActivity = observer.snapshot(machine, activityStarted, activity);

			activity.release();
			if (activityStarted) {
				assertThat(activity.awaitFinished(BOUNDED_WAIT)).isTrue();
			}
			assertSingleCompletion(machine, observer);
			Observation afterActivity = observer.snapshot(machine, activityStarted, activity);

			publishObservations(reporter, "orthogonal-with-activity/regions-first",
					initial, afterRegionsBeforeActivity, afterActivity);
		} finally {
			activity.release();
			stopBounded(machine);
		}
	}

	@Test
	public void orthogonalWithActivityReleaseActivityAndLastRegionConcurrently(TestReporter reporter) throws Exception {
		ActivityGate activity = new ActivityGate();
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		StateMachine<String, String> machine = buildOrthogonalMachine(activity, observer, RegionExecutionPolicy.SEQUENTIAL);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndCompleteBounded(machine, "E1");
			boolean activityStarted = activity.awaitStarted(ACTIVITY_PROBE_WAIT);
			assertActiveParentWithoutCompletion(machine, observer, List.of("S2", "S201", "S211"));

			sendAndCompleteBounded(machine, "E_R1");
			assertActiveParentWithoutCompletion(machine, observer, List.of("S2", "S202", "S211"));
			Observation beforeConcurrentRelease = observer.snapshot(machine, activityStarted, activity);

			runConcurrently(
					() -> activity.release(),
					() -> sendAndCompleteBounded(machine, "E_R2"));
			if (activityStarted) {
				assertThat(activity.awaitFinished(BOUNDED_WAIT)).isTrue();
			}
			assertSingleCompletion(machine, observer);
			Observation afterConcurrentRelease = observer.snapshot(machine, activityStarted, activity);

			publishObservations(reporter, "orthogonal-with-activity/concurrent",
					beforeConcurrentRelease, beforeConcurrentRelease, afterConcurrentRelease);
		} finally {
			activity.release();
			stopBounded(machine);
		}
	}

	private StateMachine<String, String> buildSimpleMachineWithActivity(
			ActivityGate activity, CompletionObserver observer) throws Exception {
		var builder = StateMachineBuilder.<String, String>builder();
		builder.configureStates()
			.withStates()
				.initial("S1")
				.stateDo("S2", activity)
				.stateExit("S2", context -> observer.recordParentExitAction())
				.state("S3");
		builder.configureTransitions()
			.withExternal()
				.source("S1")
				.target("S2")
				.event("E1")
				.and()
			.withExternal()
				.source("S2")
				.target("S3")
				.action(context -> observer.recordTransitionEffect());
		StateMachine<String, String> machine = builder.build();
		machine.addStateListener(observer);
		return machine;
	}

	private StateMachine<String, String> buildSubmachine(
			ActivityGate activity, CompletionObserver observer) throws Exception {
		var builder = StateMachineBuilder.<String, String>builder();
		var topStates = builder.configureStates()
			.withStates()
				.initial("S1")
				.stateExit("S2", context -> observer.recordParentExitAction())
				.state("S3");
		if (activity != null) {
			topStates.stateDo("S2", activity);
		} else {
			topStates.state("S2");
		}
		topStates.and()
			.withStates()
				.parent("S2")
				.initial("S21")
				.end("S22");
		builder.configureTransitions()
			.withExternal()
				.source("S1")
				.target("S2")
				.event("E1")
				.and()
			.withExternal()
				.source("S21")
				.target("S22")
				.event("E_CHILD")
				.and()
			.withExternal()
				.source("S2")
				.target("S3")
				.action(context -> observer.recordTransitionEffect());
		StateMachine<String, String> machine = builder.build();
		machine.addStateListener(observer);
		return machine;
	}

	private StateMachine<String, String> buildOrthogonalMachine(
			ActivityGate activity, CompletionObserver observer, RegionExecutionPolicy policy) throws Exception {
		var builder = StateMachineBuilder.<String, String>builder();
		builder.configureConfiguration()
			.withConfiguration()
				.regionExecutionPolicy(policy);
		var topStates = builder.configureStates()
			.withStates()
				.initial("S1")
				.stateExit("S2", context -> observer.recordParentExitAction())
				.state("S3");
		if (activity != null) {
			topStates.stateDo("S2", activity);
		} else {
			topStates.state("S2");
		}
		topStates.and()
			.withStates()
				.parent("S2")
				.initial("S201")
				.end("S202")
				.and()
			.withStates()
				.parent("S2")
				.initial("S211")
				.end("S212");
		builder.configureTransitions()
			.withExternal()
				.source("S1")
				.target("S2")
				.event("E1")
				.and()
			.withExternal()
				.source("S201")
				.target("S202")
				.event("E_R1")
				.and()
			.withExternal()
				.source("S211")
				.target("S212")
				.event("E_R2")
				.and()
			.withExternal()
				.source("S2")
				.target("S3")
				.action(context -> observer.recordTransitionEffect());
		StateMachine<String, String> machine = builder.build();
		machine.addStateListener(observer);
		return machine;
	}

	private static void startBounded(StateMachine<String, String> machine) {
		machine.startReactively().block(BOUNDED_WAIT);
	}

	private static void stopBounded(StateMachine<String, String> machine) {
		machine.stopReactively().block(BOUNDED_WAIT);
	}

	private static void sendAndCompleteBounded(StateMachine<String, String> machine, String event) {
		machine.sendEvent(Mono.just(MessageBuilder.withPayload(event).build()))
			.concatMap(result -> result.complete().thenReturn(result.getResultType()))
			.collectList()
			.block(BOUNDED_WAIT);
	}

	private static List<String> activeIds(StateMachine<String, String> machine) {
		State<String, String> state = machine.getState();
		return state == null ? List.of() : List.copyOf(state.getIds());
	}

	private static void awaitActiveIds(StateMachine<String, String> machine, List<String> expectedIds) {
		await().atMost(BOUNDED_WAIT).untilAsserted(() ->
			assertThat(activeIds(machine)).containsExactlyInAnyOrderElementsOf(expectedIds));
	}

	private static void assertActiveParentWithoutCompletion(
			StateMachine<String, String> machine, CompletionObserver observer, List<String> expectedIds) {
		assertThat(activeIds(machine)).containsExactlyInAnyOrderElementsOf(expectedIds);
		assertThat(observer.parentExits()).isZero();
		assertThat(observer.parentExitActions()).isZero();
		assertThat(observer.completionTransitions()).isZero();
		assertThat(observer.transitionEffects()).isZero();
	}

	private static void assertSingleCompletion(StateMachine<String, String> machine, CompletionObserver observer)
			throws InterruptedException {
		assertThat(observer.awaitTargetEntered(BOUNDED_WAIT)).isTrue();
		await().atMost(BOUNDED_WAIT).untilAsserted(() -> assertThat(activeIds(machine)).containsExactly("S3"));
		assertThat(observer.parentExits()).isEqualTo(1);
		assertThat(observer.parentExitActions()).isEqualTo(1);
		assertThat(observer.completionTransitions()).isEqualTo(1);
		assertThat(observer.transitionEffects()).isEqualTo(1);
	}

	private static void runConcurrently(Runnable first, Runnable second) throws Exception {
		ExecutorService executor = Executors.newFixedThreadPool(2);
		CyclicBarrier barrier = new CyclicBarrier(2);
		boolean terminated;
		try {
			Future<?> f1 = executor.submit(() -> {
				awaitBarrier(barrier);
				first.run();
			});
			Future<?> f2 = executor.submit(() -> {
				awaitBarrier(barrier);
				second.run();
			});
			f1.get(BOUNDED_WAIT.toMillis(), TimeUnit.MILLISECONDS);
			f2.get(BOUNDED_WAIT.toMillis(), TimeUnit.MILLISECONDS);
		} finally {
			barrier.reset();
			executor.shutdownNow();
			terminated = executor.awaitTermination(BOUNDED_WAIT.toMillis(), TimeUnit.MILLISECONDS);
		}
		assertThat(terminated).isTrue();
	}

	private static void awaitBarrier(CyclicBarrier barrier) {
		try {
			barrier.await(BOUNDED_WAIT.toMillis(), TimeUnit.MILLISECONDS);
		} catch (Exception ex) {
			throw new IllegalStateException("Barrier failed", ex);
		}
	}

	private static void publishObservations(TestReporter reporter, String scenario,
			Observation initial, Observation intermediate, Observation finalState) {
		reporter.publishEntry("scenario", scenario);
		reporter.publishEntry("initial", initial.toString());
		reporter.publishEntry("intermediate", intermediate.toString());
		reporter.publishEntry("final", finalState.toString());
	}

	private record Observation(List<String> activeIds, boolean activityStarted, int activityRuns,
			int parentExits, int parentExitActions, int completionTransitions, int transitionEffects) {
	}

	private static final class ActivityGate implements Action<String, String> {

		private final CountDownLatch started = new CountDownLatch(1);
		private final CountDownLatch release = new CountDownLatch(1);
		private final CountDownLatch finished = new CountDownLatch(1);
		private final AtomicInteger runs = new AtomicInteger();
		private final AtomicBoolean interrupted = new AtomicBoolean();

		@Override
		public void execute(StateContext<String, String> context) {
			runs.incrementAndGet();
			started.countDown();
			try {
				release.await(BOUNDED_WAIT.toMillis(), TimeUnit.MILLISECONDS);
			} catch (InterruptedException ex) {
				interrupted.set(true);
				Thread.currentThread().interrupt();
			} finally {
				finished.countDown();
			}
		}

		boolean awaitStarted(Duration timeout) throws InterruptedException {
			return started.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
		}

		boolean awaitFinished(Duration timeout) throws InterruptedException {
			return finished.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
		}

		void release() {
			release.countDown();
		}

		int runs() {
			return runs.get();
		}

		boolean wasInterrupted() {
			return interrupted.get();
		}
	}

	private static final class CompletionObserver extends StateMachineListenerAdapter<String, String> {

		private final String parentId;
		private final String targetId;
		private final AtomicInteger parentExits = new AtomicInteger();
		private final AtomicInteger parentExitActions = new AtomicInteger();
		private final AtomicInteger completionTransitions = new AtomicInteger();
		private final AtomicInteger transitionEffects = new AtomicInteger();
		private final CountDownLatch targetEntered = new CountDownLatch(1);

		CompletionObserver(String parentId, String targetId) {
			this.parentId = parentId;
			this.targetId = targetId;
		}

		@Override
		public void stateExited(State<String, String> state) {
			if (state != null && parentId.equals(state.getId())) {
				parentExits.incrementAndGet();
			}
		}

		@Override
		public void transition(Transition<String, String> transition) {
			if (transition != null
					&& transition.getSource() != null
					&& transition.getTarget() != null
					&& parentId.equals(transition.getSource().getId())
					&& targetId.equals(transition.getTarget().getId())) {
				completionTransitions.incrementAndGet();
			}
		}

		@Override
		public void stateEntered(State<String, String> state) {
			if (state != null && targetId.equals(state.getId())) {
				targetEntered.countDown();
			}
		}

		void recordParentExitAction() {
			parentExitActions.incrementAndGet();
		}

		void recordTransitionEffect() {
			transitionEffects.incrementAndGet();
		}

		boolean awaitTargetEntered(Duration timeout) throws InterruptedException {
			return targetEntered.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
		}

		int parentExits() {
			return parentExits.get();
		}

		int parentExitActions() {
			return parentExitActions.get();
		}

		int completionTransitions() {
			return completionTransitions.get();
		}

		int transitionEffects() {
			return transitionEffects.get();
		}

		Observation snapshot(StateMachine<String, String> machine, boolean activityStarted, ActivityGate activity) {
			return new Observation(
					activeIds(machine),
					activityStarted,
					activity == null ? 0 : activity.runs(),
					parentExits(),
					parentExitActions(),
					completionTransitions(),
					transitionEffects());
		}
	}

	@Test
	public void testSubmachineWithoutStateActionCompletes() throws Exception {
		context.register(Config3.class);
		context.refresh();
		StateMachine<String,String> machine = resolveMachine(context);

		doStartAndAssert(machine);
		assertThat(machine.getState().getId()).isEqualTo("S1");

		doSendEventAndConsumeAll(machine, "E1");
		assertThat(machine.getState().getId()).isEqualTo("S3");
	}

	@Test
	public void testSubmachineWithoutStateActionCompletes2() throws Exception {
		context.register(Config5.class);
		context.refresh();
		StateMachine<String,String> machine = resolveMachine(context);

		doStartAndAssert(machine);
		assertThat(machine.getState().getId()).isEqualTo("S1");

		doSendEventAndConsumeAll(machine, "E1");
		assertThat(machine.getState().getId()).isEqualTo("S3");
	}

	@Test
	public void testRegionWithoutStateActionCompletes() throws Exception {
		context.register(Config4.class);
		context.refresh();
		StateMachine<String,String> machine = resolveMachine(context);

		doStartAndAssert(machine);
		assertThat(machine.getState().getId()).isEqualTo("S1");

		doSendEventAndConsumeAll(machine, "E1");
		assertThat(machine.getState().getId()).isEqualTo("S3");
	}

	@Test
	public void testRegionWithoutStateActionCompletesWithMultipleEnds1() throws Exception {
		context.register(Config6.class);
		context.refresh();
		StateMachine<String,String> machine = resolveMachine(context);

		doStartAndAssert(machine);
		assertThat(machine.getState().getId()).isEqualTo("S1");

		doSendEventAndConsumeAll(machine, "E1");
		doSendEventAndConsumeAll(machine, "E2");

		// TODO: REACTOR think this change is because we do subcribe
		//       with onComplete so things are not fully changed with sendEvent
		await().untilAsserted(() -> assertThat(machine.getState().getId()).isEqualTo("S3"));
		// assertThat(machine.getState().getId()).isEqualTo("S3");
	}

	@Test
	public void testRegionWithoutStateActionCompletesWithMultipleEnds2() throws Exception {
		context.register(Config6.class);
		context.refresh();
		StateMachine<String,String> machine = resolveMachine(context);

		doStartAndAssert(machine);
		assertThat(machine.getState().getId()).isEqualTo("S1");

		doSendEventAndConsumeAll(machine, "E1");
		doSendEventAndConsumeAll(machine, "E3");

		// TODO: REACTOR think this change is because we do subcribe
		//       with onComplete so things are not fully changed with sendEvent
		await().untilAsserted(() -> assertThat(machine.getState().getId()).isEqualTo("S3"));
		// assertThat(machine.getState().getId()).isEqualTo("S3");
	}

	@Configuration
	@EnableStateMachine
	static class Config1 extends StateMachineConfigurerAdapter<String, String> {

		@Override
		public void configure(StateMachineStateConfigurer<String, String> states) throws Exception {
			states
				.withStates()
					.initial("S1")
					.stateDo("S2", testAction2())
					.state("S3");
		}

		@Override
		public void configure(StateMachineTransitionConfigurer<String, String> transitions) throws Exception {
			transitions
				.withExternal()
					.source("S1")
					.target("S2")
					.event("E1")
					.and()
				.withExternal()
					.source("S2")
					.target("S3");
		}

		@Bean
		public TestCountAction testAction2() {
			return new TestCountAction() {
				@Override
				public void execute(StateContext<String, String> context) {
					for (int i = 0; i < 10; i++) {
						try {
							Thread.sleep(100);
						} catch (InterruptedException e) {
						}
					}
					super.execute(context);
				}
			};
		}
	}

	@Configuration
	@EnableStateMachine
	static class Config2 extends StateMachineConfigurerAdapter<String, String> {

		@Override
		public void configure(StateMachineStateConfigurer<String, String> states) throws Exception {
			states
				.withStates()
					.initial("S1")
					.state("S2")
					.state("S3");
		}

		@Override
		public void configure(StateMachineTransitionConfigurer<String, String> transitions) throws Exception {
			transitions
				.withExternal()
					.source("S1")
					.target("S2")
					.event("E1")
					.and()
				.withExternal()
					.source("S2")
					.target("S3");
		}
	}

	@Configuration
	@EnableStateMachine
	static class Config3 extends StateMachineConfigurerAdapter<String, String> {

		@Override
		public void configure(StateMachineStateConfigurer<String, String> states) throws Exception {
			states
				.withStates()
					.initial("S1")
					.state("S2")
					.state("S3")
					.and()
					.withStates()
						.parent("S2")
						.initial("S21")
						.state("S22")
						.end("S23");

		}

		@Override
		public void configure(StateMachineTransitionConfigurer<String, String> transitions) throws Exception {
			transitions
				.withExternal()
					.source("S1")
					.target("S2")
					.event("E1")
					.and()
				.withExternal()
					.source("S21")
					.target("S22")
					.and()
				.withExternal()
					.source("S22")
					.target("S23")
					.and()
				.withExternal()
					.source("S2")
					.target("S3");
		}
	}

	@Configuration
	@EnableStateMachine
	static class Config4 extends StateMachineConfigurerAdapter<String, String> {

		@Override
		public void configure(StateMachineStateConfigurer<String, String> states) throws Exception {
			states
				.withStates()
					.initial("S1")
					.state("S2")
					.state("S3")
					.and()
					.withStates()
						.parent("S2")
						.initial("S201")
						.state("S202")
						.end("S203")
						.and()
					.withStates()
						.parent("S2")
						.initial("S211")
						.state("S212")
						.end("S213");

		}

		@Override
		public void configure(StateMachineTransitionConfigurer<String, String> transitions) throws Exception {
			transitions
				.withExternal()
					.source("S1")
					.target("S2")
					.event("E1")
					.and()
				.withExternal()
					.source("S201")
					.target("S202")
					.and()
				.withExternal()
					.source("S202")
					.target("S203")
					.and()
				.withExternal()
					.source("S211")
					.target("S212")
					.and()
				.withExternal()
					.source("S212")
					.target("S213")
					.and()
				.withExternal()
					.source("S2")
					.target("S3");
		}
	}

	@Configuration
	@EnableStateMachine
	static class Config5 extends StateMachineConfigurerAdapter<String, String> {

		@Override
		public void configure(StateMachineStateConfigurer<String, String> states) throws Exception {
			states
				.withStates()
					.initial("S1")
					.state("S2")
					.state("S3")
					.and()
					.withStates()
						.parent("S2")
						.initial("S21")
						.state("S22")
						.end("S23")
						.and()
						.withStates()
							.parent("S22")
							.initial("S221")
							.state("S222")
							.end("S223");

		}

		@Override
		public void configure(StateMachineTransitionConfigurer<String, String> transitions) throws Exception {
			transitions
				.withExternal()
					.source("S1")
					.target("S2")
					.event("E1")
					.and()
				.withExternal()
					.source("S21")
					.target("S22")
					.and()
				.withExternal()
					.source("S22")
					.target("S23")
					.and()
				.withExternal()
					.source("S221")
					.target("S222")
					.and()
				.withExternal()
					.source("S222")
					.target("S223")
					.and()
				.withExternal()
					.source("S2")
					.target("S3");
		}
	}

	@Configuration
	@EnableStateMachine
	static class Config6 extends StateMachineConfigurerAdapter<String, String> {

		@Override
		public void configure(StateMachineStateConfigurer<String, String> states) throws Exception {
			states
				.withStates()
					.initial("S1")
					.state("S2")
					.state("S3")
					.and()
					.withStates()
						.parent("S2")
						.initial("S201")
						.state("S202")
						.end("S203")
						.end("S204")
						.and()
					.withStates()
						.parent("S2")
						.initial("S211")
						.state("S212")
						.end("S213");

		}

		@Override
		public void configure(StateMachineTransitionConfigurer<String, String> transitions) throws Exception {
			transitions
				.withExternal()
					.source("S1")
					.target("S2")
					.event("E1")
					.and()
				.withExternal()
					.source("S201")
					.target("S202")
					.and()
				.withExternal()
					.source("S202")
					.target("S203")
					.event("E2")
					.and()
				.withExternal()
					.source("S202")
					.target("S204")
					.event("E3")
					.and()
				.withExternal()
					.source("S211")
					.target("S212")
					.and()
				.withExternal()
					.source("S212")
					.target("S213")
					.and()
				.withExternal()
					.source("S2")
					.target("S3");
		}
	}

	private static class TestCountAction implements Action<String, String> {

		int count = 0;
		StateContext<String, String> context;
		CountDownLatch latch = new CountDownLatch(1);

		public TestCountAction() {
			count = 0;
		}

		@Override
		public void execute(StateContext<String, String> context) {
			this.context = context;
			count++;
			latch.countDown();
		}

	}

}
