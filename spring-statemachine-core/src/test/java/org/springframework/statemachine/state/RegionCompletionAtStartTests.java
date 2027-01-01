/*
 * Copyright 2027 the original author or authors.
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
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.StateMachineContext;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.region.RegionExecutionPolicy;
import org.springframework.statemachine.support.DefaultStateMachineContext;
import org.springframework.statemachine.transition.TransitionConflictPolicy;

/**
 * A state with parallel regions which is active when its machine starts, either
 * as the initial state (#127) or after a restore (#119).
 */
class RegionCompletionAtStartTests {

	@TestFactory
	Stream<DynamicTest> initialStateWaitsForAllRegionsAlsoAfterRestart() {
		return variants(false, (policy, reversed, reused) -> {
			CompletionObserver observer = new CompletionObserver("S2", "S3", "A1", "B1");
			StateMachine<String, String> machine = build(observer, policy, null, reversed, true, true);
			try {
				for (int run = 1; run <= 3; run++) {
					observer.resetScope();
					startBounded(machine);
					assertWaitsInRegions(machine, observer, "A0", "B0");
					if (run == 2) {
						// this run stops before the regions have finished
						sendAndRequireAccepted(machine, "A");
						assertWaitsInRegions(machine, observer, "A1", "B0");
					} else {
						finishBothRegions(machine, observer);
					}
					stopBounded(machine);
				}
			} finally { stopBounded(machine); }
		});
	}

	@TestFactory
	Stream<DynamicTest> everyVisitWaitsForAllRegionsAndCompletesOnce() {
		return variants(false, (policy, reversed, reused) -> {
			CompletionObserver observer = new CompletionObserver("S2", "S3", "A1", "B1");
			StateMachine<String, String> machine = build(observer, policy, null, reversed, false, true);
			try {
				startBounded(machine);
				for (int visit = 1; visit <= 3; visit++) {
					observer.resetScope();
					sendAndRequireAccepted(machine, "E1");
					awaitRegions(machine);
					assertWaitsInRegions(machine, observer, "A0", "B0");
					finishBothRegions(machine, observer);
					sendAndRequireAccepted(machine, "E_BACK");
				}
			} finally { stopBounded(machine); }
		});
	}

	@TestFactory
	Stream<DynamicTest> everyRunOfTheSameMachineCompletesOnce() {
		return variants(false, (policy, reversed, reused) -> {
			CompletionObserver observer = new CompletionObserver("S2", "S3", "A1", "B1");
			StateMachine<String, String> machine = build(observer, policy, null, reversed, true, true);
			try {
				for (int run = 1; run <= 3; run++) {
					observer.resetScope();
					startBounded(machine);
					assertWaitsInRegions(machine, observer, "A0", "B0");
					finishBothRegions(machine, observer);
					stopBounded(machine);
				}
			} finally { stopBounded(machine); }
		});
	}

	@TestFactory
	Stream<DynamicTest> restoredStateWaitsForAllRegions() {
		return restoreVariants(List.of("A0", "B0"), List.of("A1", "B1"), (machine, observer) -> {
			assertWaitsInRegions(machine, observer, "A0", "B0");
			finishBothRegions(machine, observer);
		});
	}

	@TestFactory
	Stream<DynamicTest> restoredStateWithOneFinishedRegionWaitsForTheOther() {
		return restoreVariants(List.of("A1", "B0"), List.of("B1"), (machine, observer) -> {
			assertWaitsInRegions(machine, observer, "A1", "B0");
			sendAndRequireAccepted(machine, "B");
			assertSingleCompletion(machine, observer, "state-entered:B1");
		});
	}

	@TestFactory
	Stream<DynamicTest> restoredStateWithAllRegionsFinishedLeavesOnceAtStart() {
		return restoreVariants(List.of("A1", "B1"), List.of(), (machine, observer) -> {
			await().pollInterval(Duration.ofMillis(25)).during(STABILITY_WINDOW).atMost(BOUNDED_WAIT).untilAsserted(() -> {
				assertThat(activeIds(machine)).containsExactly("S3");
				assertThat(counts(observer)).containsOnly(1);
			});
		});
	}

	@TestFactory
	Stream<DynamicTest> recordWithoutOneRegionStartsThatRegionAndWaits() {
		return restoreVariants(List.of("A1"), List.of("B1"), (machine, observer) -> {
			assertWaitsInRegions(machine, observer, "A1", "B0");
			sendAndRequireAccepted(machine, "B");
			assertSingleCompletion(machine, observer, "state-entered:B1");
		});
	}

	@TestFactory
	Stream<DynamicTest> regionsWithoutEndStateKeepTheInitialStateActive() {
		return variants(false, (policy, reversed, reused) -> {
			CompletionObserver observer = new CompletionObserver("S2", "S3");
			StateMachine<String, String> machine = build(observer, policy, null, reversed, true, false);
			try {
				startBounded(machine);
				assertWaitsInRegions(machine, observer, "A0", "B0");
				sendAndRequireAccepted(machine, "A");
				sendAndRequireAccepted(machine, "B");
				assertWaitsInRegions(machine, observer, "A1", "B1");
			} finally { stopBounded(machine); }
		});
	}

	@Test
	void parallelStateInsideANestedMachineWaitsAtStartAndAfterRestore() throws Exception {
		for (boolean restored : new boolean[] { false, true }) {
			CompletionObserver observer = new CompletionObserver("S2", "S3", "A1", "B1");
			var b = StateMachineBuilder.<String, String>builder();
			b.configureStates().withStates().initial("S0").state("S0")
				.and().withStates().parent("S0").initial("S2").state("S2")
					.stateExit("S2", c -> observer.recordParentExitAction()).state("S3")
				.and().withStates().parent("S2").initial("A0").end("A1")
				.and().withStates().parent("S2").initial("B0").end("B1");
			b.configureTransitions()
				.withExternal().source("A0").target("A1").event("A").and()
				.withExternal().source("B0").target("B1").event("B").and()
				.withExternal().source("S2").target("S3").action(c -> observer.recordTransitionEffect());
			StateMachine<String, String> machine = b.build();
			machine.addStateListener(observer);
			try {
				if (restored) {
					StateMachineContext<String, String> nested = new DefaultStateMachineContext<String, String>(
							regionContexts(List.of("A0", "B0")), "S2", null, null, null);
					StateMachineContext<String, String> saved = new DefaultStateMachineContext<String, String>(
							List.of(nested), "S0", null, null, null);
					machine.getStateMachineAccessor()
						.doWithRegion(a -> a.resetStateMachineReactively(saved).block(BOUNDED_WAIT));
				}
				startBounded(machine);
				assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S0", "S2", "A0", "B0"), SETTLE_WINDOW);
				sendAndRequireAccepted(machine, "A");
				assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S0", "S2", "A1", "B0"), SETTLE_WINDOW);
				sendAndRequireAccepted(machine, "B");
				await().pollInterval(Duration.ofMillis(25)).during(STABILITY_WINDOW).atMost(BOUNDED_WAIT).untilAsserted(() -> {
					assertThat(activeIds(machine)).containsExactlyInAnyOrder("S0", "S3");
					assertThat(counts(observer)).containsOnly(1);
				});
			} finally { stopBounded(machine); }
		}
	}

	@Test
	void parentPolicyStillLeavesBeforeTheRegionsFinish() throws Exception {
		for (boolean restored : new boolean[] { false, true }) {
			CompletionObserver observer = new CompletionObserver("S2", "S3", "A1", "B1");
			StateMachine<String, String> machine = build(observer, RegionExecutionPolicy.SEQUENTIAL,
					TransitionConflictPolicy.PARENT, false, !restored, true);
			try {
				if (restored) restore(machine, List.of("A0", "B0"));
				startBounded(machine);
				await().atMost(BOUNDED_WAIT).untilAsserted(() -> assertThat(activeIds(machine)).containsExactly("S3"));
				assertThat(observer.timeline()).doesNotContain("state-entered:A1", "state-entered:B1");
			} finally { stopBounded(machine); }
		}
	}

	private interface Scenario {
		void run(RegionExecutionPolicy policy, boolean reversed, boolean reused) throws Exception;
	}

	private interface RestoredCheck {
		void run(StateMachine<String, String> machine, CompletionObserver observer) throws Exception;
	}

	private static Stream<DynamicTest> variants(boolean withReuse, Scenario scenario) {
		List<DynamicTest> tests = new ArrayList<>();
		for (RegionExecutionPolicy policy : RegionExecutionPolicy.values()) {
			for (boolean reversed : new boolean[] { false, true }) {
				for (boolean reused : withReuse ? new boolean[] { false, true } : new boolean[] { false }) {
					String name = policy + (reversed ? ", B first" : ", A first") + (reused ? ", reused machine" : ", new machine");
					tests.add(DynamicTest.dynamicTest(name, () -> scenario.run(policy, reversed, reused)));
				}
			}
		}
		return tests.stream();
	}

	private static Stream<DynamicTest> restoreVariants(List<String> regionStates, List<String> tracked, RestoredCheck check) {
		return variants(true, (policy, reversed, reused) -> {
			CompletionObserver observer = new CompletionObserver("S2", "S3", tracked.toArray(new String[0]));
			StateMachine<String, String> machine = build(observer, policy, null, reversed, false, true);
			try {
				if (reused) {
					startBounded(machine);
					sendAndRequireAccepted(machine, "E1");
					awaitRegions(machine);
					sendAndRequireAccepted(machine, "A");
					sendAndRequireAccepted(machine, "B");
					await().atMost(BOUNDED_WAIT).untilAsserted(() -> assertThat(activeIds(machine)).containsExactly("S3"));
					stopBounded(machine);
					observer.resetScope();
				}
				restore(machine, regionStates);
				startBounded(machine);
				check.run(machine, observer);
			} finally { stopBounded(machine); }
		});
	}

	/**
	 * With the parallel policy, the regions can still be starting when the event
	 * which entered the state is complete.
	 */
	private static void awaitRegions(StateMachine<String, String> machine) {
		await().atMost(BOUNDED_WAIT).untilAsserted(() ->
			assertThat(activeIds(machine)).containsExactlyInAnyOrder("S2", "A0", "B0"));
	}

	private static void finishBothRegions(StateMachine<String, String> machine, CompletionObserver observer)
			throws InterruptedException {
		sendAndRequireAccepted(machine, "A");
		assertWaitsInRegions(machine, observer, "A1", "B0");
		sendAndRequireAccepted(machine, "B");
		assertSingleCompletion(machine, observer, "state-entered:A1", "state-entered:B1");
	}

	private static void assertWaitsInRegions(StateMachine<String, String> machine, CompletionObserver observer,
			String a, String b) {
		assertParentStaysActiveWithoutCompletion(machine, observer, List.of("S2", a, b), SETTLE_WINDOW);
	}

	private static List<Integer> counts(CompletionObserver o) {
		return List.of(o.parentExits(), o.parentExitActions(), o.completionStarts(), o.completionTransitions(),
				o.transitionEffects(), o.targetEntries());
	}

	private static List<StateMachineContext<String, String>> regionContexts(List<String> regionStates) {
		List<StateMachineContext<String, String>> children = new ArrayList<>();
		for (String id : regionStates) {
			children.add(new DefaultStateMachineContext<String, String>(id, null, null, null));
		}
		return children;
	}

	private static void restore(StateMachine<String, String> machine, List<String> regionStates) {
		StateMachineContext<String, String> saved = new DefaultStateMachineContext<String, String>(
				regionContexts(regionStates), "S2", null, null, null);
		machine.getStateMachineAccessor().doWithRegion(a -> a.resetStateMachineReactively(saved).block(BOUNDED_WAIT));
	}

	private static StateMachine<String, String> build(CompletionObserver observer, RegionExecutionPolicy regionPolicy,
			TransitionConflictPolicy conflictPolicy, boolean reversed, boolean initialParent, boolean hasEnd) throws Exception {
		var b = StateMachineBuilder.<String, String>builder();
		var configuration = b.configureConfiguration().withConfiguration().regionExecutionPolicy(regionPolicy);
		if (conflictPolicy != null) configuration.transitionConflictPolicy(conflictPolicy);
		var states = b.configureStates().withStates().initial(initialParent ? "S2" : "S1").state("S2")
			.stateExit("S2", c -> observer.recordParentExitAction()).state("S3");
		for (String region : reversed ? List.of("B", "A") : List.of("A", "B")) {
			states = states.and().withStates().parent("S2").initial(region + "0");
			if (hasEnd) states.end(region + "1"); else states.state(region + "1");
		}
		var transitions = b.configureTransitions();
		if (!initialParent) transitions.withExternal().source("S1").target("S2").event("E1").and()
			.withExternal().source("S3").target("S1").event("E_BACK");
		transitions.withExternal().source("A0").target("A1").event("A").and()
			.withExternal().source("B0").target("B1").event("B").and()
			.withExternal().source("S2").target("S3").action(c -> observer.recordTransitionEffect());
		StateMachine<String, String> machine = b.build();
		machine.addStateListener(observer);
		return machine;
	}
}
