/*
 * Copyright 2026 the original author or authors.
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.statemachine.state.CompletionEventTests.*;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.StateMachineContext;
import org.springframework.statemachine.StateMachineEventResult;
import org.springframework.statemachine.StateMachineEventResult.ResultType;
import org.springframework.statemachine.action.Action;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.guard.Guard;
import org.springframework.statemachine.listener.StateMachineListenerAdapter;
import org.springframework.statemachine.support.DefaultStateMachineContext;
import org.springframework.statemachine.support.LifecycleObjectSupport;
import org.springframework.statemachine.transition.Transition;
import org.springframework.statemachine.transition.TransitionConflictPolicy;

import reactor.core.publisher.Mono;

class SubmachineCompletionTests {

	@Test
	void nestedSimpleStateCompletionDoesNotExitParentEarly() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3", "S22");
		ActivityGate childActivity = new ActivityGate(observer);
		StateMachine<String, String> machine = build(observer, null, false, true, false, false, childActivity, null, null, null);
		try {
			startBounded(machine);
			sendAndRequireAccepted(machine, "E1");
			assertThat(childActivity.awaitStarted(ACTIVITY_START_WAIT)).isTrue();
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S21"), SETTLE_WINDOW);
			childActivity.releaseAndAwaitNormalReturn(BOUNDED_WAIT);
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S21"), SETTLE_WINDOW);
			assertThat(observer.timeline()).doesNotContain("state-entered:S22");
			sendAndRequireAccepted(machine, "E_CHILD");
			assertSingleCompletion(machine, observer, "activity-finished", "state-entered:S22");
		} finally { childActivity.releaseForCleanup(); stopBounded(machine); }
	}

	@Test
	void explicitChildPolicyAndInitialParentWaitForEndState() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3", "S22");
		StateMachine<String, String> machine = build(
				observer, TransitionConflictPolicy.CHILD, true, true, false, false, null, null, null, null);
		try {
			startBounded(machine);
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S21"), SETTLE_WINDOW);
			sendAndRequireAccepted(machine, "E_CHILD");
			assertSingleCompletion(machine, observer, "state-entered:S22");
		} finally { stopBounded(machine); }
	}

	@Test
	void innerSubmachineEndDoesNotSubstituteForOuterSubmachineEnd() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3", "S223", "S23");
		var b = StateMachineBuilder.<String, String>builder();
		b.configureStates().withStates()
				.initial("S1").state("S2").stateExit("S2", c -> observer.recordParentExitAction()).state("S3")
			.and().withStates().parent("S2").initial("S22").end("S23")
			.and().withStates().parent("S22").initial("S221").end("S223");
		b.configureTransitions()
			.withExternal().source("S1").target("S2").event("E1").and()
			.withExternal().source("S221").target("S223").event("E_INNER").and()
			.withExternal().source("S22").target("S23").event("E_OUTER").and()
			.withExternal().source("S2").target("S3").action(c -> observer.recordTransitionEffect());
		StateMachine<String, String> machine = b.build();
		machine.addStateListener(observer);
		try {
			startBounded(machine);
			sendAndRequireAccepted(machine, "E1");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S22", "S221"), SETTLE_WINDOW);
			sendAndRequireAccepted(machine, "E_INNER");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S22", "S223"), SETTLE_WINDOW);
			sendAndRequireAccepted(machine, "E_OUTER");
			assertSingleCompletion(machine, observer, "state-entered:S223", "state-entered:S23");
		} finally { stopBounded(machine); }
	}

	@Test
	void noEndStateStaysActiveForTriggerlessAndLeavesOnTrigger() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3", "S22");
		AtomicInteger triggeredTransitions = new AtomicInteger();
		AtomicInteger triggeredEffects = new AtomicInteger();
		AtomicInteger s4Entries = new AtomicInteger();
		StateMachine<String, String> machine = build(
				observer, null, false, false, false, false, null, null, null, ctx -> triggeredEffects.incrementAndGet());
		machine.addStateListener(new StateMachineListenerAdapter<String, String>() {
			@Override
			public void transition(Transition<String, String> t) {
				if (t != null && t.getTrigger() != null && "E_LEAVE".equals(t.getTrigger().getEvent())
						&& "S2".equals(t.getSource().getId()) && "S4".equals(t.getTarget().getId()))
					triggeredTransitions.incrementAndGet();
			}
			@Override
			public void stateEntered(State<String, String> s) {
				if (s != null && "S4".equals(s.getId())) s4Entries.incrementAndGet();
			}
		});
		try {
			startBounded(machine);
			sendAndRequireAccepted(machine, "E1");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S21"), SETTLE_WINDOW);
			sendAndRequireAccepted(machine, "E_CHILD");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S22"), SETTLE_WINDOW);
			assertThat(List.of(triggeredTransitions.get(), triggeredEffects.get())).containsOnly(0);

			sendAndRequireAccepted(machine, "E_LEAVE");
			await().pollInterval(Duration.ofMillis(25)).during(STABILITY_WINDOW).atMost(BOUNDED_WAIT).untilAsserted(() -> {
				assertThat(activeIds(machine)).containsExactly("S4");
				assertThat(List.of(observer.parentExits(), observer.parentExitActions(), triggeredTransitions.get(),
						triggeredEffects.get(), s4Entries.get())).containsOnly(1);
				assertZeroAnonymousWork(observer);
			});
		} finally { stopBounded(machine); }
	}

	@Test
	void parentPolicyLeavesEarlyBeforeChildEndState() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3", "S22");
		StateMachine<String, String> machine = build(
				observer, TransitionConflictPolicy.PARENT, false, true, false, false, null, null, null, null);
		try {
			startBounded(machine);
			sendAndRequireAccepted(machine, "E1");
			await().pollInterval(Duration.ofMillis(25)).during(STABILITY_WINDOW).atMost(BOUNDED_WAIT).untilAsserted(() -> {
				assertThat(activeIds(machine)).containsExactly("S3");
				assertThat(List.of(observer.parentExits(), observer.parentExitActions(), observer.completionStarts(),
						observer.completionTransitions(), observer.transitionEffects(), observer.targetEntries())).containsOnly(1);
			});
			assertThat(observer.timeline()).doesNotContain("state-entered:S22");
		} finally { stopBounded(machine); }
	}

	@Test
	void secondVisitWaitsForEndStateAndExitsOncePerVisit() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3", "S22");
		StateMachine<String, String> machine = build(observer, null, false, true, true, false, null, null, null, null);
		try {
			startBounded(machine);
			for (int visit = 1; visit <= 2; visit++) {
				if (visit == 2) {
					sendAndRequireAccepted(machine, "E_BACK");
					assertThat(activeIds(machine)).containsExactly("S1");
					observer.resetScope();
				}
				sendAndRequireAccepted(machine, "E1");
				assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S21"), SETTLE_WINDOW);
				assertThat(observer.timeline()).doesNotContain("state-entered:S22");
				assertThat(observer.totalParentExits()).isEqualTo(visit - 1);
				sendAndRequireAccepted(machine, "E_CHILD");
				assertSingleCompletion(machine, observer, "state-entered:S22");
				assertThat(observer.totalParentExits()).isEqualTo(visit);
			}
		} finally { stopBounded(machine); }
	}

	@Test
	void restoredActiveChildAndParentOnlyWaitInNewAndReusedMachines() throws Exception {
		StateMachineContext<String, String> savedChild = new DefaultStateMachineContext<String, String>(
				List.of(new DefaultStateMachineContext<>("S21B", null, null, null)), "S2", null, null, null);
		StateMachineContext<String, String> parentOnly = new DefaultStateMachineContext<>("S2", null, null, null);
		for (boolean reused : new boolean[] { false, true }) {
			verifyRestore(savedChild, reused, true);
			verifyRestore(parentOnly, reused, false);
		}
	}

	@Test
	void parentGuardAndActionReceiveChildEndEventAndHeaders() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3", "S22");
		List<String> guardSeen = new CopyOnWriteArrayList<>();
		List<String> actionSeen = new CopyOnWriteArrayList<>();
		Guard<String, String> guard = ctx -> {
			guardSeen.add(ctx.getEvent() + "|" + ctx.getMessageHeader("origin") + "|" + ctx.getMessageHeader("child-only"));
			return true;
		};
		Action<String, String> action = ctx -> {
			actionSeen.add(ctx.getEvent() + "|" + ctx.getMessageHeader("origin") + "|" + ctx.getMessageHeader("child-only"));
			observer.recordTransitionEffect();
		};
		StateMachine<String, String> machine = build(observer, null, false, true, false, false, null, guard, action, null);
		try {
			startBounded(machine);
			sendAccepted(machine, MessageBuilder.withPayload("E1").setHeader("origin", "parent-entry").build());
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S21"), SETTLE_WINDOW);
			assertThat(guardSeen).isEmpty();
			assertThat(actionSeen).isEmpty();
			sendAccepted(machine, MessageBuilder.withPayload("E_CHILD")
					.setHeader("origin", "child-end").setHeader("child-only", "hdr-42").build());
			assertSingleCompletion(machine, observer, "state-entered:S22");
			assertThat(guardSeen).containsExactly("E_CHILD|child-end|hdr-42");
			assertThat(actionSeen).containsExactly("E_CHILD|child-end|hdr-42");
		} finally { stopBounded(machine); }
	}

	@Test
	void failingParentTransitionActionMatchesBaseEventResult() throws Exception {
		for (boolean withChildGuard : new boolean[] { true, false }) {
			CompletionObserver observer = new CompletionObserver("S2", "S3", "S22");
			AtomicInteger actionCalls = new AtomicInteger();
			Guard<String, String> guard = withChildGuard ? ctx -> "E_CHILD".equals(ctx.getEvent()) : null;
			Action<String, String> failAction = ctx -> { actionCalls.incrementAndGet(); throw new IllegalStateException("parent-transition-boom"); };
			StateMachine<String, String> machine = build(observer, null, false, true, false, false, null, guard, failAction, null);
			try {
				startBounded(machine);
				sendAndRequireAccepted(machine, "E1");
				assertThat(activeIds(machine)).containsExactlyInAnyOrder("S2", "S21");
				StateMachine<String, String> nested = ((AbstractState<String, String>) machine.getState()).getSubmachine();
				AtomicReference<Throwable> streamError = new AtomicReference<>();
				List<StateMachineEventResult<String, String>> results = machine
					.sendEvent(Mono.just(MessageBuilder.withPayload("E_CHILD").build()))
					.doOnError(streamError::set).collectList().block(BOUNDED_WAIT);
				List<String> observed = new CopyOnWriteArrayList<>();
				for (StateMachineEventResult<String, String> r : results) {
					String outcome = "NORMAL";
					try { r.complete().block(BOUNDED_WAIT); } catch (Throwable ex) { outcome = "ERROR:" + ex.getClass().getSimpleName(); }
					observed.add((r.getRegion() == machine ? "TOP" : r.getRegion() == nested ? "SUB" : "OTHER") + ":" + r.getResultType() + ":" + r.getMessage().getPayload() + ":" + outcome);
				}
				// Pinned against unchanged base 4d28b6079139611833bf65f28a4b94df3354151d
				assertThat(streamError.get()).isNull();
				assertThat(observer.timeline().stream().filter("state-entered:S22"::equals).count()).isEqualTo(1);
				assertThat(actionCalls.get()).isEqualTo(1);
				assertThat(activeIds(machine)).containsExactlyInAnyOrder("S2", "S22");
				assertThat(observed).containsExactly("SUB:DENIED:E_CHILD:NORMAL", "TOP:DENIED:E_CHILD:NORMAL");
			} finally { stopBounded(machine); }
		}
	}

	@Test
	void endStateActivityFinishingAfterNestedMachineStopsStillCompletesParent() throws Exception {
		for (boolean restored : new boolean[] { false, true }) {
			CompletionObserver observer = new CompletionObserver("S2", "S3", "S22");
			ActivityGate endActivity = new ActivityGate(observer);
			StateMachine<String, String> machine = buildWithEndActivity(observer, endActivity, null);
			try {
				if (restored) {
					StateMachineContext<String, String> saved = new DefaultStateMachineContext<String, String>(
							List.of(new DefaultStateMachineContext<>("S21", null, null, null)), "S2", null, null, null);
					machine.getStateMachineAccessor()
						.doWithAllRegions(a -> a.resetStateMachineReactively(saved).block(BOUNDED_WAIT));
				}
				startBounded(machine);
				if (!restored) sendAndRequireAccepted(machine, "E1");
				enterEndStateAndAwaitNestedStop(machine, "E_CHILD", endActivity);
				assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S22"), SETTLE_WINDOW);
				endActivity.releaseAndAwaitNormalReturn(BOUNDED_WAIT);
				assertSingleCompletion(machine, observer, "state-entered:S22", "activity-finished");
			} finally { endActivity.releaseForCleanup(); stopBounded(machine); }
		}
	}

	@Test
	void endStateActivityOfEarlierVisitDoesNotCompleteNextVisit() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3", "S22");
		ActivityGate endActivity = new ActivityGate(observer);
		StateMachine<String, String> machine = buildWithEndActivity(observer, endActivity, null);
		try {
			startBounded(machine);
			sendAndRequireAccepted(machine, "E1");
			enterEndStateAndAwaitNestedStop(machine, "E_CHILD", endActivity);
			sendAndRequireAccepted(machine, "E_LEAVE");
			sendAndRequireAccepted(machine, "E_BACK");
			observer.resetScope();
			sendAndRequireAccepted(machine, "E1");
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S21"), SETTLE_WINDOW);
			endActivity.releaseAndAwaitNormalReturn(BOUNDED_WAIT);
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S21"), SETTLE_WINDOW);
		} finally { endActivity.releaseForCleanup(); stopBounded(machine); }
	}

	@Test
	void endStateActivityOfEarlierVisitDoesNotCompleteOtherEndState() throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3", "S24");
		ActivityGate earlier = new ActivityGate(new CompletionObserver("S2", "S3"));
		ActivityGate current = new ActivityGate(observer);
		StateMachine<String, String> machine = buildWithEndActivity(observer, earlier, current);
		try {
			startBounded(machine);
			sendAndRequireAccepted(machine, "E1");
			enterEndStateAndAwaitNestedStop(machine, "E_CHILD", earlier);
			sendAndRequireAccepted(machine, "E_LEAVE");
			sendAndRequireAccepted(machine, "E_BACK");
			observer.resetScope();
			sendAndRequireAccepted(machine, "E1");
			enterEndStateAndAwaitNestedStop(machine, "E_OTHER", current);
			earlier.releaseAndAwaitNormalReturn(BOUNDED_WAIT);
			assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S24"), SETTLE_WINDOW);
			current.releaseAndAwaitNormalReturn(BOUNDED_WAIT);
			assertSingleCompletion(machine, observer, "state-entered:S24", "activity-finished");
		} finally { earlier.releaseForCleanup(); current.releaseForCleanup(); stopBounded(machine); }
	}

	private static void enterEndStateAndAwaitNestedStop(StateMachine<String, String> machine, String event, ActivityGate endActivity)
			throws Exception {
		StateMachine<String, String> nested = ((AbstractState<String, String>) machine.getState()).getSubmachine();
		sendAndRequireAccepted(machine, event);
		assertThat(endActivity.awaitStarted(ACTIVITY_START_WAIT)).isTrue();
		await().atMost(BOUNDED_WAIT).until(() -> !((LifecycleObjectSupport) nested).isRunning());
	}

	private static StateMachine<String, String> buildWithEndActivity(CompletionObserver observer,
			ActivityGate endActivity, ActivityGate otherEndActivity) throws Exception {
		var b = StateMachineBuilder.<String, String>builder();
		var child = b.configureStates().withStates()
				.initial("S1").state("S2").stateExit("S2", c -> observer.recordParentExitAction()).state("S3").state("S4")
			.and().withStates().parent("S2").initial("S21").stateDo("S22", endActivity).end("S22");
		var transitions = b.configureTransitions();
		if (otherEndActivity != null) {
			child.stateDo("S24", otherEndActivity).end("S24");
			transitions.withExternal().source("S21").target("S24").event("E_OTHER");
		}
		transitions
			.withExternal().source("S1").target("S2").event("E1").and()
			.withExternal().source("S21").target("S22").event("E_CHILD").and()
			.withExternal().source("S2").target("S4").event("E_LEAVE").and()
			.withExternal().source("S4").target("S1").event("E_BACK").and()
			.withExternal().source("S2").target("S3").action(c -> observer.recordTransitionEffect());
		StateMachine<String, String> machine = b.build();
		machine.addStateListener(observer);
		return machine;
	}

	private void verifyRestore(StateMachineContext<String, String> ctx, boolean reused, boolean activeChild) throws Exception {
		CompletionObserver observer = new CompletionObserver("S2", "S3", "S22");
		StateMachine<String, String> machine = build(observer, null, false, true, false, activeChild, null, null, null, null);
		try {
			if (reused) {
				startBounded(machine);
				sendAndRequireAccepted(machine, "E1");
				if (activeChild) sendAndRequireAccepted(machine, "E_STEP");
				sendAndRequireAccepted(machine, "E_CHILD");
				assertSingleCompletion(machine, observer, "state-entered:S22");
				stopBounded(machine);
				observer.resetScope();
			}
			machine.getStateMachineAccessor().doWithAllRegions(a -> a.resetStateMachineReactively(ctx).block(BOUNDED_WAIT));
			startBounded(machine);
			if (activeChild) {
				assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", "S21B"), SETTLE_WINDOW);
				sendAndRequireAccepted(machine, "E_CHILD");
				assertSingleCompletion(machine, observer, "state-entered:S22");
			} else {
				await().pollInterval(Duration.ofMillis(25)).during(SETTLE_WINDOW).atMost(BOUNDED_WAIT).untilAsserted(() -> {
					assertThat(((LifecycleObjectSupport) machine).isRunning()).isTrue();
					assertThat(activeIds(machine)).contains("S2").doesNotContain("S3");
					assertThat(List.of(observer.parentExits(), observer.parentExitActions())).containsOnly(0);
					assertZeroAnonymousWork(observer);
				});
			}
		} finally { stopBounded(machine); }
	}

	private static void assertZeroAnonymousWork(CompletionObserver o) {
		assertThat(List.of(o.completionStarts(), o.completionTransitions(), o.transitionEffects(), o.targetEntries()))
			.containsOnly(0);
	}

	private static StateMachine<String, String> build(CompletionObserver observer, TransitionConflictPolicy policy,
			boolean initialParent, boolean hasEnd, boolean returnToS1, boolean withMidChild,
			ActivityGate s21Activity, Guard<String, String> parentGuard, Action<String, String> parentAction,
			Action<String, String> leaveAction) throws Exception {
		var b = StateMachineBuilder.<String, String>builder();
		if (policy != null) b.configureConfiguration().withConfiguration().transitionConflictPolicy(policy);
		var top = b.configureStates().withStates();
		if (initialParent) top.initial("S2"); else top.initial("S1").state("S2");
		top.stateExit("S2", ctx -> observer.recordParentExitAction()).state("S3");
		if (leaveAction != null) top.state("S4");
		var child = top.and().withStates().parent("S2").initial("S21");
		if (s21Activity != null) child.stateDo("S21", s21Activity);
		if (withMidChild) child.state("S21B");
		if (hasEnd) child.end("S22"); else child.state("S22");
		var tr = b.configureTransitions();
		if (!initialParent) tr.withExternal().source("S1").target("S2").event("E1").and();
		if (withMidChild) tr.withExternal().source("S21").target("S21B").event("E_STEP").and().withExternal().source("S21B").target("S22").event("E_CHILD").and();
		else tr.withExternal().source("S21").target("S22").event("E_CHILD").and();
		if (returnToS1) tr.withExternal().source("S3").target("S1").event("E_BACK").and();
		if (leaveAction != null) tr.withExternal().source("S2").target("S4").event("E_LEAVE").action(leaveAction).and();
		var parentTr = tr.withExternal().source("S2").target("S3");
		if (parentGuard != null) parentTr.guard(parentGuard);
		parentTr.action(parentAction != null ? parentAction : ctx -> observer.recordTransitionEffect());
		StateMachine<String, String> machine = b.build();
		machine.addStateListener(observer);
		return machine;
	}

	private static void sendAccepted(StateMachine<String, String> machine, Message<String> msg) {
		List<ResultType> results = machine.sendEvent(Mono.just(msg))
			.concatMap(r -> r.complete().thenReturn(r.getResultType())).collectList().block(BOUNDED_WAIT);
		assertThat(results).isNotNull().contains(ResultType.ACCEPTED);
	}
}
