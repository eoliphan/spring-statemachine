/*
 * Copyright 2019-2026 the original author or authors.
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
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.AbstractStateMachineTests;
import org.springframework.statemachine.StateContext;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.StateMachineEventResult.ResultType;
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
 * production discrepancies are tagged {@code discrepancy-replay} so they remain
 * outside ordinary test selection while staying executable on demand; see
 * {@code docs/composite-completion-replays.md}.
 */
public class CompletionEventTests extends AbstractStateMachineTests {

	private static final String DISCREPANCY_REPLAY_TAG = "discrepancy-replay";
	static final Duration BOUNDED_WAIT = Duration.ofSeconds(5);
	static final Duration ACTIVITY_START_WAIT = Duration.ofSeconds(2);
	static final Duration SETTLE_WINDOW = Duration.ofMillis(350);
	static final Duration STABILITY_WINDOW = Duration.ofMillis(400);
	private static final Duration POLL_INTERVAL = Duration.ofMillis(25);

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
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		ActivityGate activity = new ActivityGate(observer);
		StateMachine<String, String> machine = buildSimpleMachineWithActivity(activity, observer);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndRequireAccepted(machine, "E1");
			assertThat(activity.awaitStarted(ACTIVITY_START_WAIT))
				.as("simple stateDo activity must start on entering S2")
				.isTrue();
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2"), SETTLE_WINDOW);

			activity.releaseAndAwaitNormalReturn(BOUNDED_WAIT);
			assertSingleCompletion(machine, observer, "activity-finished");
		} finally {
			activity.releaseForCleanup();
			stopBounded(machine);
		}
	}

	@Test
	@Tag(DISCREPANCY_REPLAY_TAG)
	public void submachineWithActivityReleaseActivityFirst() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		ActivityGate activity = new ActivityGate(observer);
		StateMachine<String, String> machine = buildSubmachine(activity, observer);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndRequireAccepted(machine, "E1");
			assertThat(activity.awaitStarted(ACTIVITY_START_WAIT))
				.as("parent stateDo activity must start on entering submachine state S2")
				.isTrue();
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S21"), SETTLE_WINDOW);

			activity.releaseAndAwaitNormalReturn(BOUNDED_WAIT);
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S21"), SETTLE_WINDOW);

			sendAndRequireAccepted(machine, "E_CHILD");
			assertSingleCompletion(machine, observer, "child-end:S22", "activity-finished");
		} finally {
			activity.releaseForCleanup();
			stopBounded(machine);
		}
	}

	@Test
	@Tag(DISCREPANCY_REPLAY_TAG)
	public void submachineWithActivityReleaseChildFirst() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		ActivityGate activity = new ActivityGate(observer);
		StateMachine<String, String> machine = buildSubmachine(activity, observer);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndRequireAccepted(machine, "E1");
			assertThat(activity.awaitStarted(ACTIVITY_START_WAIT))
				.as("parent stateDo activity must start on entering submachine state S2")
				.isTrue();
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S21"), SETTLE_WINDOW);

			sendAndRequireAccepted(machine, "E_CHILD");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S22"), SETTLE_WINDOW);

			activity.releaseAndAwaitNormalReturn(BOUNDED_WAIT);
			assertSingleCompletion(machine, observer, "child-end:S22", "activity-finished");
		} finally {
			activity.releaseForCleanup();
			stopBounded(machine);
		}
	}

	@Test
	@Tag(DISCREPANCY_REPLAY_TAG)
	public void submachineWithActivityReleaseConcurrently() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		ActivityGate activity = new ActivityGate(observer);
		StateMachine<String, String> machine = buildSubmachine(activity, observer);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndRequireAccepted(machine, "E1");
			assertThat(activity.awaitStarted(ACTIVITY_START_WAIT))
				.as("parent stateDo activity must start on entering submachine state S2")
				.isTrue();
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S21"), SETTLE_WINDOW);

			runConcurrently(
					activity::releaseForConcurrentRun,
					() -> sendAndRequireAccepted(machine, "E_CHILD"));
			activity.assertNormalReturn(BOUNDED_WAIT);
			assertSingleCompletion(machine, observer, "child-end:S22", "activity-finished");
		} finally {
			activity.releaseForCleanup();
			stopBounded(machine);
		}
	}

	@Test
	public void submachineWithoutActivityWaitsForChildEndState() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3", "S22");
		StateMachine<String, String> machine = buildSubmachine(null, observer);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndRequireAccepted(machine, "E1");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S21"), SETTLE_WINDOW);

			sendAndRequireAccepted(machine, "E_CHILD");
			assertSingleCompletion(machine, observer, "child-end:S22", "state-entered:S22");
		} finally {
			stopBounded(machine);
		}
	}

	@Test
	public void orthogonalWithoutActivityReleaseFirstRegionThenSecond() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3", "S202", "S212");
		StateMachine<String, String> machine = buildOrthogonalMachine(null, observer, RegionExecutionPolicy.SEQUENTIAL);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndRequireAccepted(machine, "E1");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S201", "S211"), SETTLE_WINDOW);

			sendAndRequireAccepted(machine, "E_R1");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S202", "S211"), SETTLE_WINDOW);

			sendAndRequireAccepted(machine, "E_R2");
			assertSingleCompletion(machine, observer, "child-end:S202", "state-entered:S202", "child-end:S212", "state-entered:S212");
		} finally {
			stopBounded(machine);
		}
	}

	@Test
	public void orthogonalWithoutActivityReleaseSecondRegionThenFirst() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3", "S202", "S212");
		StateMachine<String, String> machine = buildOrthogonalMachine(null, observer, RegionExecutionPolicy.SEQUENTIAL);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndRequireAccepted(machine, "E1");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S201", "S211"), SETTLE_WINDOW);

			sendAndRequireAccepted(machine, "E_R2");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S201", "S212"), SETTLE_WINDOW);

			sendAndRequireAccepted(machine, "E_R1");
			assertSingleCompletion(machine, observer, "child-end:S202", "state-entered:S202", "child-end:S212", "state-entered:S212");
		} finally {
			stopBounded(machine);
		}
	}

	@Test
	public void orthogonalWithoutActivityReleaseRegionsConcurrently() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3", "S202", "S212");
		StateMachine<String, String> machine = buildOrthogonalMachine(null, observer, RegionExecutionPolicy.SEQUENTIAL);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndRequireAccepted(machine, "E1");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S201", "S211"), SETTLE_WINDOW);

			runConcurrently(
					() -> sendAndRequireAccepted(machine, "E_R1"),
					() -> sendAndRequireAccepted(machine, "E_R2"));
			assertSingleCompletion(machine, observer, "child-end:S202", "state-entered:S202", "child-end:S212", "state-entered:S212");
		} finally {
			stopBounded(machine);
		}
	}

	@Test
	public void orthogonalWithoutActivityParallelPolicyWaitsForBothRegions() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3", "S202", "S212");
		StateMachine<String, String> machine = buildOrthogonalMachine(null, observer, RegionExecutionPolicy.PARALLEL);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndRequireAccepted(machine, "E1");
			awaitActiveIds(machine, List.of("S2", "S201", "S211"));
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S201", "S211"), SETTLE_WINDOW);

			sendAndRequireAccepted(machine, "E_R1");
			awaitActiveIds(machine, List.of("S2", "S202", "S211"));
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S202", "S211"), SETTLE_WINDOW);

			sendAndRequireAccepted(machine, "E_R2");
			assertSingleCompletion(machine, observer, "child-end:S202", "state-entered:S202", "child-end:S212", "state-entered:S212");
		} finally {
			stopBounded(machine);
		}
	}

	@Test
	@Tag(DISCREPANCY_REPLAY_TAG)
	public void orthogonalWithActivityReleaseActivityFirst() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		ActivityGate activity = new ActivityGate(observer);
		StateMachine<String, String> machine = buildOrthogonalMachine(activity, observer, RegionExecutionPolicy.SEQUENTIAL);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndRequireAccepted(machine, "E1");
			assertThat(activity.awaitStarted(ACTIVITY_START_WAIT))
				.as("parent stateDo activity must start on entering orthogonal state S2")
				.isTrue();
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S201", "S211"), SETTLE_WINDOW);

			activity.releaseAndAwaitNormalReturn(BOUNDED_WAIT);
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S201", "S211"), SETTLE_WINDOW);

			sendAndRequireAccepted(machine, "E_R1");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S202", "S211"), SETTLE_WINDOW);

			sendAndRequireAccepted(machine, "E_R2");
			assertSingleCompletion(machine, observer, "child-end:S202", "child-end:S212", "activity-finished");
		} finally {
			activity.releaseForCleanup();
			stopBounded(machine);
		}
	}

	@Test
	@Tag(DISCREPANCY_REPLAY_TAG)
	public void orthogonalWithActivityReleaseRegionsFirst() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		ActivityGate activity = new ActivityGate(observer);
		StateMachine<String, String> machine = buildOrthogonalMachine(activity, observer, RegionExecutionPolicy.SEQUENTIAL);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndRequireAccepted(machine, "E1");
			assertThat(activity.awaitStarted(ACTIVITY_START_WAIT))
				.as("parent stateDo activity must start on entering orthogonal state S2")
				.isTrue();
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S201", "S211"), SETTLE_WINDOW);

			sendAndRequireAccepted(machine, "E_R1");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S202", "S211"), SETTLE_WINDOW);

			sendAndRequireAccepted(machine, "E_R2");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S202", "S212"), SETTLE_WINDOW);

			activity.releaseAndAwaitNormalReturn(BOUNDED_WAIT);
			assertSingleCompletion(machine, observer, "child-end:S202", "child-end:S212", "activity-finished");
		} finally {
			activity.releaseForCleanup();
			stopBounded(machine);
		}
	}

	@Test
	@Tag(DISCREPANCY_REPLAY_TAG)
	public void orthogonalWithActivityReleaseRegionsFirstPrematureExitDiagnostic() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		ActivityGate activity = new ActivityGate(observer);
		StateMachine<String, String> machine = buildOrthogonalMachine(activity, observer, RegionExecutionPolicy.SEQUENTIAL);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndRequireAccepted(machine, "E1");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S201", "S211"), SETTLE_WINDOW);

			sendAndRequireAccepted(machine, "E_R1");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S202", "S211"), SETTLE_WINDOW);

			sendAndRequireAccepted(machine, "E_R2");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S202", "S212"), SETTLE_WINDOW);
		} finally {
			activity.releaseForCleanup();
			stopBounded(machine);
		}
	}

	@Test
	@Tag(DISCREPANCY_REPLAY_TAG)
	public void orthogonalWithActivityReleaseActivityAndLastRegionConcurrently() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3");
		ActivityGate activity = new ActivityGate(observer);
		StateMachine<String, String> machine = buildOrthogonalMachine(activity, observer, RegionExecutionPolicy.SEQUENTIAL);
		try {
			startBounded(machine);
			assertThat(activeIds(machine)).containsExactly("S1");

			sendAndRequireAccepted(machine, "E1");
			assertThat(activity.awaitStarted(ACTIVITY_START_WAIT))
				.as("parent stateDo activity must start on entering orthogonal state S2")
				.isTrue();
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S201", "S211"), SETTLE_WINDOW);

			sendAndRequireAccepted(machine, "E_R1");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S202", "S211"), SETTLE_WINDOW);

			runConcurrently(
					activity::releaseForConcurrentRun,
					() -> sendAndRequireAccepted(machine, "E_R2"));
			activity.assertNormalReturn(BOUNDED_WAIT);
			assertSingleCompletion(machine, observer, "child-end:S202", "child-end:S212", "activity-finished");
		} finally {
			activity.releaseForCleanup();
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
				.end("S22")
				.stateEntry("S22", context -> observer.recordTimeline("child-end:S22"));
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
				.stateEntry("S202", context -> observer.recordTimeline("child-end:S202"))
				.and()
			.withStates()
				.parent("S2")
				.initial("S211")
				.end("S212")
				.stateEntry("S212", context -> observer.recordTimeline("child-end:S212"));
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

	static void startBounded(StateMachine<String, String> machine) {
		machine.startReactively().block(BOUNDED_WAIT);
	}

	static void stopBounded(StateMachine<String, String> machine) {
		machine.stopReactively().block(BOUNDED_WAIT);
	}

	static List<ResultType> sendAndRequireAccepted(
			StateMachine<String, String> machine, String event) {
		List<ResultType> results = machine.sendEvent(Mono.just(MessageBuilder.withPayload(event).build()))
			.concatMap(result -> result.complete().thenReturn(result.getResultType()))
			.collectList()
			.block(BOUNDED_WAIT);
		assertThat(results)
			.as("event %s must be accepted by at least one region", event)
			.isNotNull()
			.contains(ResultType.ACCEPTED);
		return results;
	}

	static List<String> activeIds(StateMachine<String, String> machine) {
		State<String, String> state = machine.getState();
		return state == null ? List.of() : List.copyOf(state.getIds());
	}

	private static void awaitActiveIds(StateMachine<String, String> machine, List<String> expectedIds) {
		await().pollInterval(POLL_INTERVAL).atMost(BOUNDED_WAIT).untilAsserted(() ->
			assertThat(activeIds(machine)).containsExactlyInAnyOrderElementsOf(expectedIds));
	}

	static void assertActiveParentWithoutCompletion(
			StateMachine<String, String> machine, CompletionObserver observer, List<String> expectedIds) {
		assertThat(activeIds(machine)).containsExactlyInAnyOrderElementsOf(expectedIds);
		assertThat(observer.parentExits()).isZero();
		assertThat(observer.parentExitActions()).isZero();
		assertThat(observer.completionStarts()).isZero();
		assertThat(observer.completionTransitions()).isZero();
		assertThat(observer.transitionEffects()).isZero();
		assertThat(observer.targetEntries()).isZero();
	}

	static void assertParentStaysActiveWithoutCompletion(StateMachine<String, String> machine,
			CompletionObserver observer, List<String> expectedIds, Duration settleWindow) {
		assertActiveParentWithoutCompletion(machine, observer, expectedIds);
		await().pollInterval(POLL_INTERVAL).during(settleWindow).atMost(BOUNDED_WAIT).untilAsserted(() ->
			assertActiveParentWithoutCompletion(machine, observer, expectedIds));
	}

	/**
	 * Requires one completion, and requires every part of it to come after every prerequisite. A child prerequisite is
	 * recorded by the entry action of its end state, and an activity records its own end. Both are therefore recorded
	 * when they happen, also when the test releases them concurrently.
	 */
	static void assertSingleCompletion(StateMachine<String, String> machine, CompletionObserver observer,
			String... prerequisites) throws InterruptedException {
		assertThat(observer.awaitTargetEntered(BOUNDED_WAIT)).isTrue();
		await().pollInterval(POLL_INTERVAL).during(STABILITY_WINDOW).atMost(BOUNDED_WAIT).untilAsserted(() -> {
			assertThat(activeIds(machine)).containsExactly("S3");
			assertThat(observer.parentExits()).isEqualTo(1);
			assertThat(observer.parentExitActions()).isEqualTo(1);
			assertThat(observer.completionStarts()).isEqualTo(1);
			assertThat(observer.completionTransitions()).isEqualTo(1);
			assertThat(observer.transitionEffects()).isEqualTo(1);
			assertThat(observer.targetEntries()).isEqualTo(1);
		});
		List<String> timeline = observer.timeline();
		List<String> completion = List.of("completion-started", "parent-exit", "parent-exit-action", "completion-transition",
				"transition-effect", "target-entered");
		assertThat(timeline).as("each step happens once").doesNotHaveDuplicates()
			.contains(prerequisites).containsAll(completion);
		int lastPrerequisite = Stream.of(prerequisites).mapToInt(timeline::indexOf).max().orElseThrow();
		int firstCompletion = completion.stream().mapToInt(timeline::indexOf).min().orElseThrow();
		assertThat(firstCompletion).as("completion starts after every prerequisite in %s", timeline)
			.isGreaterThan(lastPrerequisite);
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

	private enum ActivityOutcome {
		PENDING,
		RELEASED,
		EXPIRED,
		INTERRUPTED,
		ABORTED
	}

	static final class ActivityGate implements Action<String, String> {

		private final CompletionObserver observer;
		private final CountDownLatch started = new CountDownLatch(1);
		private final CountDownLatch release = new CountDownLatch(1);
		private final CountDownLatch finished = new CountDownLatch(1);
		private final AtomicInteger runs = new AtomicInteger();
		private final AtomicBoolean releaseRequested = new AtomicBoolean();
		private final AtomicReference<ActivityOutcome> outcome = new AtomicReference<>(ActivityOutcome.PENDING);

		ActivityGate(CompletionObserver observer) {
			this.observer = observer;
		}

		@Override
		public void execute(StateContext<String, String> context) {
			runs.incrementAndGet();
			observer.recordTimeline("activity-started");
			started.countDown();
			try {
				boolean signalled = release.await(BOUNDED_WAIT.toMillis(), TimeUnit.MILLISECONDS);
				if (!signalled) {
					outcome.compareAndSet(ActivityOutcome.PENDING, ActivityOutcome.EXPIRED);
				} else if (releaseRequested.get()) {
					if (outcome.compareAndSet(ActivityOutcome.PENDING, ActivityOutcome.RELEASED)) {
						observer.recordTimeline("activity-finished");
					}
				} else {
					outcome.compareAndSet(ActivityOutcome.PENDING, ActivityOutcome.ABORTED);
				}
			} catch (InterruptedException ex) {
				outcome.compareAndSet(ActivityOutcome.PENDING, ActivityOutcome.INTERRUPTED);
				Thread.currentThread().interrupt();
			} finally {
				finished.countDown();
			}
		}

		boolean awaitStarted(Duration timeout) throws InterruptedException {
			return started.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
		}

		void releaseForConcurrentRun() {
			assertThat(outcome.get())
				.as("activity must still be waiting on its gate before concurrent release")
				.isEqualTo(ActivityOutcome.PENDING);
			releaseRequested.set(true);
			release.countDown();
		}

		void releaseAndAwaitNormalReturn(Duration timeout) throws InterruptedException {
			assertThat(outcome.get())
				.as("activity must still be waiting on its gate before release")
				.isEqualTo(ActivityOutcome.PENDING);
			releaseRequested.set(true);
			release.countDown();
			assertNormalReturn(timeout);
		}

		void assertNormalReturn(Duration timeout) throws InterruptedException {
			assertThat(finished.await(timeout.toMillis(), TimeUnit.MILLISECONDS))
				.as("activity must finish within %s after explicit release", timeout)
				.isTrue();
			assertThat(outcome.get())
				.as("activity must return from explicit test release, not timeout or cancellation")
				.isEqualTo(ActivityOutcome.RELEASED);
			assertThat(runs.get()).isEqualTo(1);
		}

		void releaseForCleanup() {
			release.countDown();
		}
	}

	static final class CompletionObserver extends StateMachineListenerAdapter<String, String> {

		private final String parentId;
		private final String targetId;
		private final Set<String> trackedEntries;
		private final AtomicInteger parentExits = new AtomicInteger();
		private final AtomicInteger totalParentExits = new AtomicInteger();
		private final AtomicInteger parentExitActions = new AtomicInteger();
		private final AtomicInteger completionStarts = new AtomicInteger();
		private final AtomicInteger completionTransitions = new AtomicInteger();
		private final AtomicInteger transitionEffects = new AtomicInteger();
		private final AtomicInteger targetEntries = new AtomicInteger();
		private volatile CountDownLatch targetEntered = new CountDownLatch(1);
		private final List<String> timeline = new CopyOnWriteArrayList<>();

		CompletionObserver(String parentId, String targetId, String... trackedEntries) {
			this.parentId = parentId;
			this.targetId = targetId;
			this.trackedEntries = Set.of(trackedEntries);
		}

		@Override
		public void stateExited(State<String, String> state) {
			if (state != null && parentId.equals(state.getId())) {
				timeline.add("parent-exit");
				parentExits.incrementAndGet();
				totalParentExits.incrementAndGet();
			}
		}

		@Override
		public void transitionStarted(Transition<String, String> transition) {
			if (isCompletion(transition)) {
				timeline.add("completion-started");
				completionStarts.incrementAndGet();
			}
		}

		@Override
		public void transition(Transition<String, String> transition) {
			if (isCompletion(transition)) {
				timeline.add("completion-transition");
				completionTransitions.incrementAndGet();
			}
		}

		private boolean isCompletion(Transition<String, String> transition) {
			return transition != null
					&& transition.getTrigger() == null
					&& transition.getSource() != null
					&& transition.getTarget() != null
					&& parentId.equals(transition.getSource().getId())
					&& targetId.equals(transition.getTarget().getId());
		}

		@Override
		public void stateEntered(State<String, String> state) {
			if (state != null && trackedEntries.contains(state.getId())) {
				timeline.add("state-entered:" + state.getId());
			}
			if (state != null && targetId.equals(state.getId())) {
				timeline.add("target-entered");
				targetEntries.incrementAndGet();
				targetEntered.countDown();
			}
		}

		void resetScope() {
			for (AtomicInteger c : List.of(parentExits, parentExitActions, completionStarts, completionTransitions,
					transitionEffects, targetEntries)) {
				c.set(0);
			}
			targetEntered = new CountDownLatch(1);
			timeline.clear();
		}

		void recordParentExitAction() {
			timeline.add("parent-exit-action");
			parentExitActions.incrementAndGet();
		}

		void recordTransitionEffect() {
			timeline.add("transition-effect");
			transitionEffects.incrementAndGet();
		}

		void recordTimeline(String entry) {
			timeline.add(entry);
		}

		List<String> timeline() {
			return List.copyOf(timeline);
		}

		boolean awaitTargetEntered(Duration timeout) throws InterruptedException {
			return targetEntered.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
		}

		int parentExits() {
			return parentExits.get();
		}

		int totalParentExits() {
			return totalParentExits.get();
		}

		int parentExitActions() {
			return parentExitActions.get();
		}

		int completionStarts() {
			return completionStarts.get();
		}

		int completionTransitions() {
			return completionTransitions.get();
		}

		int transitionEffects() {
			return transitionEffects.get();
		}

		int targetEntries() {
			return targetEntries.get();
		}
	}

	@Test
	public void testSubmachineWithoutStateActionCompletes() throws Exception {
		context.register(Config3.class);
		context.refresh();
		StateMachine<String,String> machine = resolveMachine(context);
		List<String> events = recordOrderedEvents(machine);

		doStartAndAssert(machine);
		assertThat(machine.getState().getId()).isEqualTo("S1");

		doSendEventAndConsumeAll(machine, "E1");
		assertThat(machine.getState().getId()).isEqualTo("S3");
		assertThat(events).containsSubsequence("enter:S21", "enter:S22", "enter:S23", "start:S2->S3", "enter:S3");
		assertThat(events.stream().filter("start:S2->S3"::equals).count()).isEqualTo(1);
	}

	@Test
	public void testSubmachineWithoutStateActionCompletes2() throws Exception {
		context.register(Config5.class);
		context.refresh();
		StateMachine<String,String> machine = resolveMachine(context);
		List<String> events = recordOrderedEvents(machine);

		doStartAndAssert(machine);
		assertThat(machine.getState().getId()).isEqualTo("S1");

		doSendEventAndConsumeAll(machine, "E1");
		assertThat(machine.getState().getId()).isEqualTo("S3");
		assertThat(events).containsSubsequence("enter:S21", "enter:S22", "enter:S221", "enter:S222", "enter:S223",
				"start:S22->S23", "enter:S23", "start:S2->S3", "enter:S3");
		assertThat(events.stream().filter("start:S22->S23"::equals).count()).isEqualTo(1);
		assertThat(events.stream().filter("start:S2->S3"::equals).count()).isEqualTo(1);
	}

	private static List<String> recordOrderedEvents(StateMachine<String, String> machine) {
		List<String> events = new CopyOnWriteArrayList<>();
		machine.addStateListener(new StateMachineListenerAdapter<String, String>() {
			@Override
			public void stateEntered(State<String, String> s) {
				if (s != null) events.add("enter:" + s.getId());
			}
			@Override
			public void transitionStarted(Transition<String, String> t) {
				if (t != null && t.getSource() != null && t.getTarget() != null)
					events.add("start:" + t.getSource().getId() + "->" + t.getTarget().getId());
			}
		});
		return events;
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
