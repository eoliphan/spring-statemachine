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
package org.springframework.statemachine.persist;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.StateMachineContext;
import org.springframework.statemachine.StateMachineEventResult.ResultType;
import org.springframework.statemachine.StateMachinePersist;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.config.configurers.StateConfigurer.History;

import reactor.core.publisher.Mono;

/**
 * Complete snapshot rollback verification at the {@link StateMachinePersister} seam (#54).
 * <p>
 * Every fixture declares its snapshot scope and logical machine explicitly rather than
 * inferring scope from an empty history map. History is observed solely by entering
 * through history states and comparing active leaves, inactive grandchildren, history
 * re-entry, the next event and entry action counts. Separate identically seeded
 * pre-rollback controls prove that later history was actually remembered before rollback.
 * <p>
 * Ordinary tests stay green without asserting leaked history or extra initial-substate
 * entry actions as expected behavior. See {@code docs/complete-snapshot-rollback-replays.md}
 * for grouped failing replays of each confirmed discrepancy.
 */
class CompleteSnapshotRollbackTests {

	private static final Log log = LogFactory.getLog(CompleteSnapshotRollbackTests.class);
	private static final String LOGICAL_MACHINE = "order-1001";
	private static final String ORDER_PAYLOAD_KEY = "orderId";

	enum SnapshotScope {
		COMPLETE_SNAPSHOT,
		PARTIAL_OBSERVATION,
		PARTIAL_UPDATE
	}

	private record SnapshotFixture(SnapshotScope scope, String logicalMachine, String storageKey,
			String description) {
	}

	private record ProbeResult(List<String> activeAfterRestore, Map<String, Integer> restoreActionCounts,
			Object orderPayloadAfterRestore, List<ResultType> reenterResults, List<String> activeAfterReenter,
			Map<String, Integer> reenterActionCounts, List<ResultType> nextEventResults,
			List<String> activeAfterNextEvent, Map<String, Integer> nextEventActionCounts) {
	}

	private static final class MachineHarness {
		final StateMachine<String, String> machine;
		final Map<String, Integer> entryCounts = new ConcurrentHashMap<>();
		final List<String> entryTrace = new CopyOnWriteArrayList<>();

		MachineHarness(StateMachine<String, String> machine) {
			this.machine = machine;
		}

		void recordEntry(String state) {
			entryCounts.merge(state, 1, Integer::sum);
			entryTrace.add(state);
		}

		void resetActions() {
			entryCounts.clear();
			entryTrace.clear();
		}

		Map<String, Integer> snapshotActionCounts() {
			return new TreeMap<>(entryCounts);
		}
	}

	private static final class InMemoryStore implements StateMachinePersist<String, String, String> {
		private final Map<String, StateMachineContext<String, String>> records = new LinkedHashMap<>();

		@Override
		public void write(StateMachineContext<String, String> context, String contextObj) {
			records.put(contextObj, context);
		}

		@Override
		public StateMachineContext<String, String> read(String contextObj) {
			return records.get(contextObj);
		}

		List<String> keys() {
			return new ArrayList<>(records.keySet());
		}
	}

	private MachineHarness buildShallowWithInactiveBranch() throws Exception {
		var holder = new MachineHarness[1];
		var builder = StateMachineBuilder.<String, String>builder();
		builder.configureConfiguration().withConfiguration().machineId(LOGICAL_MACHINE);
		builder.configureStates()
				.withStates()
					.initial("S1")
					.stateEntry("S1", ctx -> holder[0].recordEntry("S1"))
					.stateEntry("S2", ctx -> holder[0].recordEntry("S2"))
					.stateEntry("S3", ctx -> holder[0].recordEntry("S3"))
				.and().withStates()
					.parent("S2")
					.initial("S21")
					.stateEntry("S21", ctx -> holder[0].recordEntry("S21"))
					.stateEntry("S21_DONE", ctx -> holder[0].recordEntry("S21_DONE"))
					.stateEntry("S2A", ctx -> holder[0].recordEntry("S2A"))
					.stateEntry("S2A_DONE", ctx -> holder[0].recordEntry("S2A_DONE"))
					.stateEntry("S22", ctx -> holder[0].recordEntry("S22"))
					.stateEntry("S22_DONE", ctx -> holder[0].recordEntry("S22_DONE"))
					.stateEntry("S23", ctx -> holder[0].recordEntry("S23"))
					.history("H2", History.SHALLOW)
				.and().withStates()
					.parent("S23")
					.initial("S231")
					.stateEntry("S231", ctx -> holder[0].recordEntry("S231"))
					.stateEntry("S231_DONE", ctx -> holder[0].recordEntry("S231_DONE"))
					.stateEntry("S232", ctx -> holder[0].recordEntry("S232"))
					.stateEntry("S232_DONE", ctx -> holder[0].recordEntry("S232_DONE"))
					.history("H23", History.SHALLOW);
		builder.configureTransitions()
				.withExternal().source("S1").target("S2A").event("selectS2A")
				.and().withExternal().source("S1").target("S232").event("enterBranch")
				.and().withExternal().source("S232").target("S22").event("selectS22")
				.and().withExternal().source("S2").target("S3").event("leave")
				.and().withExternal().source("S2").target("S1").event("returnS1")
				.and().withExternal().source("S3").target("S1").event("backToS1")
				.and().withExternal().source("S1").target("H2").event("reenterH2")
				.and().withExternal().source("S21").target("H23").event("reenterH23")
				.and().withExternal().source("S2A").target("H23").event("reenterH23")
				.and().withExternal().source("S22").target("H23").event("reenterH23")
				.and().withExternal().source("S21").target("S21_DONE").event("advance")
				.and().withExternal().source("S2A").target("S2A_DONE").event("advance")
				.and().withExternal().source("S22").target("S22_DONE").event("advance")
				.and().withExternal().source("S231").target("S231_DONE").event("advanceBranch")
				.and().withExternal().source("S232").target("S232_DONE").event("advanceBranch");
		var harness = new MachineHarness(builder.build());
		holder[0] = harness;
		return harness;
	}

	private MachineHarness buildDefaultHistoryModel() throws Exception {
		var holder = new MachineHarness[1];
		var builder = StateMachineBuilder.<String, String>builder();
		builder.configureConfiguration().withConfiguration().machineId(LOGICAL_MACHINE);
		builder.configureStates()
				.withStates()
					.initial("S1")
					.stateEntry("S1", ctx -> holder[0].recordEntry("S1"))
					.stateEntry("S2", ctx -> holder[0].recordEntry("S2"))
					.stateEntry("S3", ctx -> holder[0].recordEntry("S3"))
				.and().withStates()
					.parent("S2")
					.initial("S21")
					.stateEntry("S21", ctx -> holder[0].recordEntry("S21"))
					.stateEntry("S2_DEFAULT", ctx -> holder[0].recordEntry("S2_DEFAULT"))
					.stateEntry("S2_DEFAULT_DONE", ctx -> holder[0].recordEntry("S2_DEFAULT_DONE"))
					.stateEntry("S22", ctx -> holder[0].recordEntry("S22"))
					.stateEntry("S22_DONE", ctx -> holder[0].recordEntry("S22_DONE"))
					.history("H2", History.SHALLOW);
		builder.configureTransitions()
				.withHistory().source("H2").target("S2_DEFAULT")
				.and().withExternal().source("S1").target("S22").event("selectS22")
				.and().withExternal().source("S2").target("S3").event("leave")
				.and().withExternal().source("S3").target("S1").event("backToS1")
				.and().withExternal().source("S1").target("H2").event("reenterH2")
				.and().withExternal().source("S2_DEFAULT").target("S2_DEFAULT_DONE").event("advance")
				.and().withExternal().source("S22").target("S22_DONE").event("advance");
		var harness = new MachineHarness(builder.build());
		holder[0] = harness;
		return harness;
	}

	private MachineHarness buildDeepHistoryModel() throws Exception {
		var holder = new MachineHarness[1];
		var builder = StateMachineBuilder.<String, String>builder();
		builder.configureConfiguration().withConfiguration().machineId(LOGICAL_MACHINE);
		builder.configureStates()
				.withStates()
					.initial("S1")
					.stateEntry("S1", ctx -> holder[0].recordEntry("S1"))
					.stateEntry("S2", ctx -> holder[0].recordEntry("S2"))
					.stateEntry("S3", ctx -> holder[0].recordEntry("S3"))
				.and().withStates()
					.parent("S2")
					.initial("S21")
					.stateEntry("S21", ctx -> holder[0].recordEntry("S21"))
					.stateEntry("S21_DONE", ctx -> holder[0].recordEntry("S21_DONE"))
					.stateEntry("S23", ctx -> holder[0].recordEntry("S23"))
					.history("H2", History.DEEP)
				.and().withStates()
					.parent("S23")
					.initial("S231")
					.stateEntry("S231", ctx -> holder[0].recordEntry("S231"))
					.stateEntry("S232", ctx -> holder[0].recordEntry("S232"))
					.stateEntry("S232_DONE", ctx -> holder[0].recordEntry("S232_DONE"));
		builder.configureTransitions()
				.withExternal().source("S1").target("S232").event("enterBranch")
				.and().withExternal().source("S2").target("S3").event("leave")
				.and().withExternal().source("S3").target("S1").event("backToS1")
				.and().withExternal().source("S1").target("H2").event("reenterH2")
				.and().withExternal().source("S21").target("S21_DONE").event("advance")
				.and().withExternal().source("S232").target("S232_DONE").event("advance");
		var harness = new MachineHarness(builder.build());
		holder[0] = harness;
		return harness;
	}

	private static List<ResultType> send(StateMachine<String, String> machine, String event) {
		return machine.sendEvent(Mono.just(MessageBuilder.withPayload(event).build()))
				.concatMap(result -> result.complete().thenReturn(result.getResultType()))
				.collectList()
				.block(Duration.ofSeconds(5));
	}

	private static List<String> activeIds(StateMachine<String, String> machine) {
		return List.copyOf(machine.getState().getIds());
	}

	private static void seedShallowAndGrandchildLaterHistory(MachineHarness harness, String logicalMachine) {
		harness.machine.startReactively().block();
		harness.machine.getExtendedState().getVariables().put(ORDER_PAYLOAD_KEY, logicalMachine);
		assertThat(send(harness.machine, "enterBranch")).contains(ResultType.ACCEPTED);
		assertThat(activeIds(harness.machine)).containsExactlyInAnyOrder("S2", "S23", "S232");
		assertThat(send(harness.machine, "selectS22")).contains(ResultType.ACCEPTED);
		assertThat(activeIds(harness.machine)).containsExactlyInAnyOrder("S2", "S22");
		assertThat(send(harness.machine, "leave")).contains(ResultType.ACCEPTED);
		assertThat(activeIds(harness.machine)).containsExactly("S3");
	}

	private static void seedDefaultLaterHistory(MachineHarness harness, String logicalMachine) {
		harness.machine.startReactively().block();
		harness.machine.getExtendedState().getVariables().put(ORDER_PAYLOAD_KEY, logicalMachine);
		assertThat(send(harness.machine, "selectS22")).contains(ResultType.ACCEPTED);
		assertThat(activeIds(harness.machine)).containsExactlyInAnyOrder("S2", "S22");
		assertThat(send(harness.machine, "leave")).contains(ResultType.ACCEPTED);
		assertThat(activeIds(harness.machine)).containsExactly("S3");
	}

	private static void seedDeepLaterHistory(MachineHarness harness, String logicalMachine) {
		harness.machine.startReactively().block();
		harness.machine.getExtendedState().getVariables().put(ORDER_PAYLOAD_KEY, logicalMachine);
		assertThat(send(harness.machine, "enterBranch")).contains(ResultType.ACCEPTED);
		assertThat(activeIds(harness.machine)).containsExactlyInAnyOrder("S2", "S23", "S232");
		assertThat(send(harness.machine, "leave")).contains(ResultType.ACCEPTED);
		assertThat(activeIds(harness.machine)).containsExactly("S3");
	}

	/**
	 * One path that the model allows after the restore: the active states and entry actions of the history re-entry,
	 * then of the next event. {@code initialEntries} are initial states on the way to another target. Their entry
	 * actions may also run once. Whether that is allowed is an open question of the #54 replays.
	 */
	private record Path(Set<String> reentered, Set<String> entries, Set<String> initialEntries, Set<String> next,
			String nextEntry) {

		boolean matchesReentry(List<String> active, Map<String, Integer> actionCounts) {
			var actions = new TreeMap<>(actionCounts);
			initialEntries.forEach(state -> actions.remove(state, 1));
			return Set.copyOf(active).equals(reentered) && actions.equals(once(entries));
		}

		boolean matches(ProbeResult probe) {
			return matchesReentry(probe.activeAfterReenter(), probe.reenterActionCounts())
					&& Set.copyOf(probe.activeAfterNextEvent()).equals(next)
					&& probe.nextEventActionCounts().equals(once(Set.of(nextEntry)));
		}

		private static Map<String, Integer> once(Set<String> states) {
			return states.stream().collect(Collectors.toMap(state -> state, state -> 1));
		}
	}

	private static final Path H2_S21 = new Path(Set.of("S2", "S21"), Set.of("S2", "S21"), Set.of(),
			Set.of("S2", "S21_DONE"), "S21_DONE");
	private static final Path H2_S22 = new Path(Set.of("S2", "S22"), Set.of("S2", "S22"), Set.of("S21"),
			Set.of("S2", "S22_DONE"), "S22_DONE");
	private static final Path H2_S2A = new Path(Set.of("S2", "S2A"), Set.of("S2", "S2A"), Set.of("S21"),
			Set.of("S2", "S2A_DONE"), "S2A_DONE");
	private static final Path H2_DEFAULT = new Path(Set.of("S2", "S2_DEFAULT"), Set.of("S2", "S2_DEFAULT"),
			Set.of("S21"), Set.of("S2", "S2_DEFAULT_DONE"), "S2_DEFAULT_DONE");
	private static final Path H2_DEEP_S232 = new Path(Set.of("S2", "S23", "S232"), Set.of("S2", "S23", "S232"),
			Set.of("S21", "S231"), Set.of("S2", "S23", "S232_DONE"), "S232_DONE");
	private static final Path H23_S231 = new Path(Set.of("S2", "S23", "S231"), Set.of("S23", "S231"), Set.of(),
			Set.of("S2", "S23", "S231_DONE"), "S231_DONE");
	private static final Path H23_S232 = new Path(Set.of("S2", "S23", "S232"), Set.of("S23", "S232"), Set.of("S231"),
			Set.of("S2", "S23", "S232_DONE"), "S232_DONE");

	/**
	 * A reused machine must follow the restored record. It may instead follow the later history: that is the
	 * discrepancy of the #54 replays, and this check does not call it correct. Every other result fails.
	 */
	private static void assertReusedProbe(ProbeResult probe, String expectedOrderId, Path restored, Path later) {
		assertThat(probe.orderPayloadAfterRestore()).isEqualTo(expectedOrderId);
		assertThat(probe.reenterResults()).contains(ResultType.ACCEPTED);
		assertThat(probe.nextEventResults()).contains(ResultType.ACCEPTED);
		assertThat(restored.matches(probe) || later.matches(probe))
				.as("%s follows %s or %s", probe, restored, later).isTrue();
	}

	private ProbeResult restoreAndProbe(StateMachinePersister<String, String, String> persister,
			MachineHarness harness, String storageKey, String reenterEvent, String nextEvent) throws Exception {
		harness.resetActions();
		persister.restore(harness.machine, storageKey);
		var activeAfterRestore = activeIds(harness.machine);
		var restoreActions = harness.snapshotActionCounts();
		assertThat(restoreActions).as("entry actions during restore").isEmpty();
		assertThat(activeAfterRestore).containsExactly("S1");
		var orderPayload = harness.machine.getExtendedState().getVariables().get(ORDER_PAYLOAD_KEY);

		harness.resetActions();
		var reenterResults = send(harness.machine, reenterEvent);
		var activeAfterReenter = activeIds(harness.machine);
		var reenterActions = harness.snapshotActionCounts();

		harness.resetActions();
		var nextResults = send(harness.machine, nextEvent);
		var activeAfterNext = activeIds(harness.machine);
		var nextActions = harness.snapshotActionCounts();

		return new ProbeResult(activeAfterRestore, restoreActions, orderPayload, reenterResults, activeAfterReenter,
				reenterActions, nextResults, activeAfterNext, nextActions);
	}

	private ProbeResult restoreAndProbeInactiveGrandchild(StateMachinePersister<String, String, String> persister,
			MachineHarness harness, String storageKey, Path... allowedH2) throws Exception {
		harness.resetActions();
		persister.restore(harness.machine, storageKey);
		var activeAfterRestore = activeIds(harness.machine);
		var restoreActions = harness.snapshotActionCounts();
		assertThat(restoreActions).as("entry actions during restore").isEmpty();
		assertThat(activeAfterRestore).containsExactly("S1");
		var orderPayload = harness.machine.getExtendedState().getVariables().get(ORDER_PAYLOAD_KEY);

		// Enter S2 via H2 first, then enter inactive nested branch S23 via its own history H23.
		harness.resetActions();
		assertThat(send(harness.machine, "reenterH2")).contains(ResultType.ACCEPTED);
		var activeAfterH2 = activeIds(harness.machine);
		var h2Actions = harness.snapshotActionCounts();
		assertThat(List.of(allowedH2)).as("H2 re-entry %s %s", activeAfterH2, h2Actions)
				.anyMatch(path -> path.matchesReentry(activeAfterH2, h2Actions));
		harness.resetActions();
		var reenterResults = send(harness.machine, "reenterH23");
		var activeAfterReenter = activeIds(harness.machine);
		var reenterActions = harness.snapshotActionCounts();

		harness.resetActions();
		var nextResults = send(harness.machine, "advanceBranch");
		var activeAfterNext = activeIds(harness.machine);
		var nextActions = harness.snapshotActionCounts();

		return new ProbeResult(activeAfterRestore, restoreActions, orderPayload, reenterResults, activeAfterReenter,
				reenterActions, nextResults, activeAfterNext, nextActions);
	}

	@Test
	void rollbackUnsetHistoryIntoFreshAndReusedMachines(TestReporter reporter) throws Exception {
		var fixture = new SnapshotFixture(SnapshotScope.COMPLETE_SNAPSHOT, LOGICAL_MACHINE,
				"order-1001-unset", "Complete snapshot at S1 with unset H2 and H23 history");
		var store = new InMemoryStore();
		var persister = new DefaultStateMachinePersister<>(store);

		// Capture older complete snapshot before any history is set.
		var origin = buildShallowWithInactiveBranch();
		var preRollbackControlH2 = buildShallowWithInactiveBranch();
		var preRollbackControlH23 = buildShallowWithInactiveBranch();
		var freshForH2 = buildShallowWithInactiveBranch();
		var reusedForH2 = buildShallowWithInactiveBranch();
		var freshForGrandchild = buildShallowWithInactiveBranch();
		var reusedForGrandchild = buildShallowWithInactiveBranch();
		try {
			origin.machine.startReactively().block();
			origin.machine.getExtendedState().getVariables().put(ORDER_PAYLOAD_KEY, fixture.logicalMachine());
			assertThat(activeIds(origin.machine)).containsExactly("S1");
			persister.persist(origin.machine, fixture.storageKey());

			var saved = store.read(fixture.storageKey());
			assertThat(saved).isNotNull();
			assertThat(saved.getState()).isEqualTo("S1");
			assertThat(saved.getHistoryStates()).isEmpty();
			assertThat(saved.getExtendedState().getVariables())
					.containsEntry(ORDER_PAYLOAD_KEY, fixture.logicalMachine());

			// Prove behaviorally on independent identically seeded pre-rollback controls that H2 remembers S22
			// and inactive nested branch H23 remembers S232 prior to rollback.
			seedShallowAndGrandchildLaterHistory(preRollbackControlH2, fixture.logicalMachine());
			assertThat(send(preRollbackControlH2.machine, "backToS1")).contains(ResultType.ACCEPTED);
			assertThat(send(preRollbackControlH2.machine, "reenterH2")).contains(ResultType.ACCEPTED);
			assertThat(activeIds(preRollbackControlH2.machine)).containsExactlyInAnyOrder("S2", "S22");
			assertThat(send(preRollbackControlH2.machine, "advance")).contains(ResultType.ACCEPTED);
			assertThat(activeIds(preRollbackControlH2.machine)).containsExactlyInAnyOrder("S2", "S22_DONE");

			seedShallowAndGrandchildLaterHistory(preRollbackControlH23, fixture.logicalMachine());
			assertThat(send(preRollbackControlH23.machine, "backToS1")).contains(ResultType.ACCEPTED);
			assertThat(send(preRollbackControlH23.machine, "reenterH2")).contains(ResultType.ACCEPTED);
			assertThat(send(preRollbackControlH23.machine, "reenterH23")).contains(ResultType.ACCEPTED);
			assertThat(activeIds(preRollbackControlH23.machine)).containsExactlyInAnyOrder("S2", "S23", "S232");
			assertThat(send(preRollbackControlH23.machine, "advanceBranch")).contains(ResultType.ACCEPTED);
			assertThat(activeIds(preRollbackControlH23.machine)).containsExactlyInAnyOrder("S2", "S23", "S232_DONE");

			// Populate H2 -> S22 and inactive nested branch H23 -> S232 on both reused machines identically.
			seedShallowAndGrandchildLaterHistory(reusedForH2, fixture.logicalMachine());
			seedShallowAndGrandchildLaterHistory(reusedForGrandchild, fixture.logicalMachine());

			// Probe 1: direct composite history H2 on fresh vs reused.
			var freshH2 = restoreAndProbe(persister, freshForH2, fixture.storageKey(), "reenterH2", "advance");
			var reusedH2 = restoreAndProbe(persister, reusedForH2, fixture.storageKey(), "reenterH2", "advance");

			// Probe 2: inactive nested branch grandchild history H23 on fresh vs reused.
			var freshH23 = restoreAndProbeInactiveGrandchild(persister, freshForGrandchild, fixture.storageKey(), H2_S21);
			var reusedH23 = restoreAndProbeInactiveGrandchild(persister, reusedForGrandchild, fixture.storageKey(),
					H2_S21, H2_S22);

			reporter.publishEntry("fixture", fixture.toString());
			reporter.publishEntry("storeKeys", store.keys().toString());
			reporter.publishEntry("freshH2", freshH2.toString());
			reporter.publishEntry("reusedH2", reusedH2.toString());
			reporter.publishEntry("freshH23", freshH23.toString());
			reporter.publishEntry("reusedH23", reusedH23.toString());

			log.info("SHALLOW_ROLLBACK fixture=" + fixture + " keys=" + store.keys()
					+ "\n  freshH2=" + freshH2
					+ "\n  reusedH2=" + reusedH2
					+ "\n  freshH23=" + freshH23
					+ "\n  reusedH23=" + reusedH23);

			// Contract assertions for fresh machine (unset H2 -> normal entry S2/S21; unset H23 -> S2/S23/S231).
			assertThat(freshH2.activeAfterRestore()).containsExactly("S1");
			assertThat(freshH2.restoreActionCounts()).isEmpty();
			assertThat(freshH2.orderPayloadAfterRestore()).isEqualTo(fixture.logicalMachine());
			assertThat(freshH2.reenterResults()).contains(ResultType.ACCEPTED);
			assertThat(freshH2.activeAfterReenter()).containsExactlyInAnyOrder("S2", "S21");
			assertThat(freshH2.reenterActionCounts()).isEqualTo(Map.of("S2", 1, "S21", 1));
			assertThat(freshH2.nextEventResults()).contains(ResultType.ACCEPTED);
			assertThat(freshH2.activeAfterNextEvent()).containsExactlyInAnyOrder("S2", "S21_DONE");
			assertThat(freshH2.nextEventActionCounts()).isEqualTo(Map.of("S21_DONE", 1));

			assertThat(freshH23.activeAfterRestore()).containsExactly("S1");
			assertThat(freshH23.restoreActionCounts()).isEmpty();
			assertThat(freshH23.orderPayloadAfterRestore()).isEqualTo(fixture.logicalMachine());
			assertThat(freshH23.reenterResults()).contains(ResultType.ACCEPTED);
			assertThat(freshH23.activeAfterReenter()).containsExactlyInAnyOrder("S2", "S23", "S231");
			assertThat(freshH23.reenterActionCounts()).isEqualTo(Map.of("S23", 1, "S231", 1));
			assertThat(freshH23.nextEventResults()).contains(ResultType.ACCEPTED);
			assertThat(freshH23.activeAfterNextEvent()).containsExactlyInAnyOrder("S2", "S23", "S231_DONE");
			assertThat(freshH23.nextEventActionCounts()).isEqualTo(Map.of("S231_DONE", 1));

			// Restore-time and event-acceptance invariants on reused machines (never assert retained S22/S232
			// as expected; grouped reused == fresh checks live in the isolated #54 replay).
			assertReusedProbe(reusedH2, fixture.logicalMachine(), H2_S21, H2_S22);
			assertReusedProbe(reusedH23, fixture.logicalMachine(), H23_S231, H23_S232);
		} finally {
			for (var h : List.of(origin, preRollbackControlH2, preRollbackControlH23,
					freshForH2, reusedForH2, freshForGrandchild, reusedForGrandchild)) {
				h.machine.stopReactively().block();
			}
		}
	}

	@Test
	void rollbackUnsetHistoryWithDefaultTransitionIntoFreshAndReusedMachines(TestReporter reporter) throws Exception {
		var fixture = new SnapshotFixture(SnapshotScope.COMPLETE_SNAPSHOT, LOGICAL_MACHINE,
				"order-1001-unset-default", "Complete snapshot at S1 with unset H2 and default history target S2_DEFAULT");
		var store = new InMemoryStore();
		var persister = new DefaultStateMachinePersister<>(store);

		var origin = buildDefaultHistoryModel();
		var preRollbackControl = buildDefaultHistoryModel();
		var fresh = buildDefaultHistoryModel();
		var reused = buildDefaultHistoryModel();
		try {
			origin.machine.startReactively().block();
			origin.machine.getExtendedState().getVariables().put(ORDER_PAYLOAD_KEY, fixture.logicalMachine());
			persister.persist(origin.machine, fixture.storageKey());

			// Prove behaviorally on an identically seeded control that H2 remembers S22 before rollback.
			seedDefaultLaterHistory(preRollbackControl, fixture.logicalMachine());
			assertThat(send(preRollbackControl.machine, "backToS1")).contains(ResultType.ACCEPTED);
			assertThat(send(preRollbackControl.machine, "reenterH2")).contains(ResultType.ACCEPTED);
			assertThat(activeIds(preRollbackControl.machine)).containsExactlyInAnyOrder("S2", "S22");
			assertThat(send(preRollbackControl.machine, "advance")).contains(ResultType.ACCEPTED);
			assertThat(activeIds(preRollbackControl.machine)).containsExactlyInAnyOrder("S2", "S22_DONE");

			seedDefaultLaterHistory(reused, fixture.logicalMachine());

			var freshProbe = restoreAndProbe(persister, fresh, fixture.storageKey(), "reenterH2", "advance");
			var reusedProbe = restoreAndProbe(persister, reused, fixture.storageKey(), "reenterH2", "advance");

			reporter.publishEntry("fixture", fixture.toString());
			reporter.publishEntry("freshDefault", freshProbe.toString());
			reporter.publishEntry("reusedDefault", reusedProbe.toString());

			log.info("DEFAULT_ROLLBACK fixture=" + fixture
					+ "\n  freshDefault=" + freshProbe
					+ "\n  reusedDefault=" + reusedProbe);

			assertThat(freshProbe.activeAfterRestore()).containsExactly("S1");
			assertThat(freshProbe.restoreActionCounts()).isEmpty();
			assertThat(freshProbe.orderPayloadAfterRestore()).isEqualTo(fixture.logicalMachine());
			assertThat(freshProbe.reenterResults()).contains(ResultType.ACCEPTED);
			assertThat(freshProbe.activeAfterReenter()).containsExactlyInAnyOrder("S2", "S2_DEFAULT");
			// Selected path entries S2 and S2_DEFAULT must each fire once; exact selected-path exclusion
			// of extra S21=1 lives in the isolated #54 replay.
			assertThat(H2_DEFAULT.matches(freshProbe)).as("%s", freshProbe).isTrue();
			assertThat(freshProbe.nextEventResults()).contains(ResultType.ACCEPTED);
			assertThat(freshProbe.activeAfterNextEvent()).containsExactlyInAnyOrder("S2", "S2_DEFAULT_DONE");
			assertThat(freshProbe.nextEventActionCounts()).isEqualTo(Map.of("S2_DEFAULT_DONE", 1));

			assertReusedProbe(reusedProbe, fixture.logicalMachine(), H2_DEFAULT, H2_S22);
		} finally {
			for (var h : List.of(origin, preRollbackControl, fresh, reused)) {
				h.machine.stopReactively().block();
			}
		}
	}

	@Test
	void rollbackUnsetDeepHistoryIntoFreshAndReusedMachines(TestReporter reporter) throws Exception {
		var fixture = new SnapshotFixture(SnapshotScope.COMPLETE_SNAPSHOT, LOGICAL_MACHINE,
				"order-1001-unset-deep", "Complete snapshot at S1 with unset deep history H2");
		var store = new InMemoryStore();
		var persister = new DefaultStateMachinePersister<>(store);

		var origin = buildDeepHistoryModel();
		var preRollbackControl = buildDeepHistoryModel();
		var fresh = buildDeepHistoryModel();
		var reused = buildDeepHistoryModel();
		try {
			origin.machine.startReactively().block();
			origin.machine.getExtendedState().getVariables().put(ORDER_PAYLOAD_KEY, fixture.logicalMachine());
			persister.persist(origin.machine, fixture.storageKey());

			// Prove behaviorally on an identically seeded control that deep H2 remembers S232 before rollback.
			seedDeepLaterHistory(preRollbackControl, fixture.logicalMachine());
			assertThat(send(preRollbackControl.machine, "backToS1")).contains(ResultType.ACCEPTED);
			assertThat(send(preRollbackControl.machine, "reenterH2")).contains(ResultType.ACCEPTED);
			assertThat(activeIds(preRollbackControl.machine)).containsExactlyInAnyOrder("S2", "S23", "S232");
			assertThat(send(preRollbackControl.machine, "advance")).contains(ResultType.ACCEPTED);
			assertThat(activeIds(preRollbackControl.machine)).containsExactlyInAnyOrder("S2", "S23", "S232_DONE");

			seedDeepLaterHistory(reused, fixture.logicalMachine());

			var freshProbe = restoreAndProbe(persister, fresh, fixture.storageKey(), "reenterH2", "advance");
			var reusedProbe = restoreAndProbe(persister, reused, fixture.storageKey(), "reenterH2", "advance");

			reporter.publishEntry("fixture", fixture.toString());
			reporter.publishEntry("freshDeep", freshProbe.toString());
			reporter.publishEntry("reusedDeep", reusedProbe.toString());

			log.info("DEEP_ROLLBACK fixture=" + fixture
					+ "\n  freshDeep=" + freshProbe
					+ "\n  reusedDeep=" + reusedProbe);

			assertThat(freshProbe.activeAfterRestore()).containsExactly("S1");
			assertThat(freshProbe.restoreActionCounts()).isEmpty();
			assertThat(freshProbe.orderPayloadAfterRestore()).isEqualTo(fixture.logicalMachine());
			assertThat(freshProbe.reenterResults()).contains(ResultType.ACCEPTED);
			assertThat(freshProbe.activeAfterReenter()).containsExactlyInAnyOrder("S2", "S21");
			assertThat(freshProbe.reenterActionCounts()).isEqualTo(Map.of("S2", 1, "S21", 1));
			assertThat(freshProbe.nextEventResults()).contains(ResultType.ACCEPTED);
			assertThat(freshProbe.activeAfterNextEvent()).containsExactlyInAnyOrder("S2", "S21_DONE");
			assertThat(freshProbe.nextEventActionCounts()).isEqualTo(Map.of("S21_DONE", 1));

			assertReusedProbe(reusedProbe, fixture.logicalMachine(), H2_S21, H2_DEEP_S232);
		} finally {
			for (var h : List.of(origin, preRollbackControl, fresh, reused)) {
				h.machine.stopReactively().block();
			}
		}
	}

	@Test
	void rollbackEarlierPopulatedHistoryReplacesDirectHistoryOnReusedMachine(TestReporter reporter) throws Exception {
		var fixture = new SnapshotFixture(SnapshotScope.COMPLETE_SNAPSHOT, LOGICAL_MACHINE,
				"order-1001-h2-s2a-h23-unset",
				"Complete snapshot at S1 with H2=S2A and unset inactive grandchild H23");
		var store = new InMemoryStore();
		var persister = new DefaultStateMachinePersister<>(store);

		var origin = buildShallowWithInactiveBranch();
		var preRollbackControlH2 = buildShallowWithInactiveBranch();
		var preRollbackControlH23 = buildShallowWithInactiveBranch();
		var freshH2 = buildShallowWithInactiveBranch();
		var reusedH2 = buildShallowWithInactiveBranch();
		var freshH23 = buildShallowWithInactiveBranch();
		var reusedH23 = buildShallowWithInactiveBranch();
		try {
			origin.machine.startReactively().block();
			origin.machine.getExtendedState().getVariables().put(ORDER_PAYLOAD_KEY, fixture.logicalMachine());
			assertThat(send(origin.machine, "selectS2A")).contains(ResultType.ACCEPTED);
			assertThat(activeIds(origin.machine)).containsExactlyInAnyOrder("S2", "S2A");
			assertThat(send(origin.machine, "returnS1")).contains(ResultType.ACCEPTED);
			assertThat(activeIds(origin.machine)).containsExactly("S1");
			persister.persist(origin.machine, fixture.storageKey());

			var saved = store.read(fixture.storageKey());
			assertThat(saved).isNotNull();
			assertThat(saved.getState()).isEqualTo("S1");
			assertThat(saved.getHistoryStates()).containsExactlyEntriesOf(Map.of("S2", "S2A"));
			assertThat(saved.getExtendedState().getVariables())
					.containsEntry(ORDER_PAYLOAD_KEY, fixture.logicalMachine());

			// Prove behaviorally on identically seeded controls that later H2=S22 and H23=S232 are remembered.
			seedShallowAndGrandchildLaterHistory(preRollbackControlH2, fixture.logicalMachine());
			assertThat(send(preRollbackControlH2.machine, "backToS1")).contains(ResultType.ACCEPTED);
			assertThat(send(preRollbackControlH2.machine, "reenterH2")).contains(ResultType.ACCEPTED);
			assertThat(activeIds(preRollbackControlH2.machine)).containsExactlyInAnyOrder("S2", "S22");
			assertThat(send(preRollbackControlH2.machine, "advance")).contains(ResultType.ACCEPTED);
			assertThat(activeIds(preRollbackControlH2.machine)).containsExactlyInAnyOrder("S2", "S22_DONE");

			seedShallowAndGrandchildLaterHistory(preRollbackControlH23, fixture.logicalMachine());
			assertThat(send(preRollbackControlH23.machine, "backToS1")).contains(ResultType.ACCEPTED);
			assertThat(send(preRollbackControlH23.machine, "reenterH2")).contains(ResultType.ACCEPTED);
			assertThat(send(preRollbackControlH23.machine, "reenterH23")).contains(ResultType.ACCEPTED);
			assertThat(activeIds(preRollbackControlH23.machine)).containsExactlyInAnyOrder("S2", "S23", "S232");
			assertThat(send(preRollbackControlH23.machine, "advanceBranch")).contains(ResultType.ACCEPTED);
			assertThat(activeIds(preRollbackControlH23.machine)).containsExactlyInAnyOrder("S2", "S23", "S232_DONE");

			seedShallowAndGrandchildLaterHistory(reusedH2, fixture.logicalMachine());
			seedShallowAndGrandchildLaterHistory(reusedH23, fixture.logicalMachine());

			var freshH2Probe = restoreAndProbe(persister, freshH2, fixture.storageKey(), "reenterH2", "advance");
			var reusedH2Probe = restoreAndProbe(persister, reusedH2, fixture.storageKey(), "reenterH2", "advance");
			var freshH23Probe = restoreAndProbeInactiveGrandchild(persister, freshH23, fixture.storageKey(), H2_S2A);
			var reusedH23Probe = restoreAndProbeInactiveGrandchild(persister, reusedH23, fixture.storageKey(), H2_S2A);

			reporter.publishEntry("fixture", fixture.toString());
			reporter.publishEntry("freshH2Populated", freshH2Probe.toString());
			reporter.publishEntry("reusedH2Populated", reusedH2Probe.toString());
			reporter.publishEntry("freshH23Populated", freshH23Probe.toString());
			reporter.publishEntry("reusedH23Populated", reusedH23Probe.toString());

			log.info("POPULATED_ROLLBACK fixture=" + fixture
					+ "\n  freshH2Populated=" + freshH2Probe
					+ "\n  reusedH2Populated=" + reusedH2Probe
					+ "\n  freshH23Populated=" + freshH23Probe
					+ "\n  reusedH23Populated=" + reusedH23Probe);

			// Populated direct child history H2=S2A IS replaced on both fresh and reused machines, with
			// silent restoration and matching re-entry/next-event action counts (exact selected-path exclusion
			// of extra S21=1 lives in the isolated #54 replay).
			assertThat(freshH2Probe.activeAfterRestore()).containsExactly("S1");
			assertThat(freshH2Probe.restoreActionCounts()).isEmpty();
			assertThat(freshH2Probe.orderPayloadAfterRestore()).isEqualTo(fixture.logicalMachine());
			assertThat(freshH2Probe.reenterResults()).contains(ResultType.ACCEPTED);
			assertThat(freshH2Probe.activeAfterReenter()).containsExactlyInAnyOrder("S2", "S2A");
			assertThat(H2_S2A.matches(freshH2Probe)).as("%s", freshH2Probe).isTrue();
			assertThat(freshH2Probe.nextEventResults()).contains(ResultType.ACCEPTED);
			assertThat(freshH2Probe.activeAfterNextEvent()).containsExactlyInAnyOrder("S2", "S2A_DONE");
			assertThat(freshH2Probe.nextEventActionCounts()).isEqualTo(Map.of("S2A_DONE", 1));

			assertThat(reusedH2Probe.activeAfterRestore()).containsExactly("S1");
			assertThat(reusedH2Probe.restoreActionCounts()).isEmpty();
			assertThat(reusedH2Probe.orderPayloadAfterRestore()).isEqualTo(fixture.logicalMachine());
			assertThat(reusedH2Probe.reenterResults()).contains(ResultType.ACCEPTED);
			assertThat(reusedH2Probe.activeAfterReenter()).containsExactlyInAnyOrder("S2", "S2A");
			assertThat(reusedH2Probe.reenterActionCounts()).isEqualTo(freshH2Probe.reenterActionCounts());
			assertThat(reusedH2Probe.nextEventResults()).contains(ResultType.ACCEPTED);
			assertThat(reusedH2Probe.activeAfterNextEvent()).containsExactlyInAnyOrder("S2", "S2A_DONE");
			assertThat(reusedH2Probe.nextEventActionCounts()).isEqualTo(freshH2Probe.nextEventActionCounts());

			// Inactive grandchild H23 is unset in the older snapshot; fresh enters S231.
			assertThat(freshH23Probe.activeAfterRestore()).containsExactly("S1");
			assertThat(freshH23Probe.restoreActionCounts()).isEmpty();
			assertThat(freshH23Probe.orderPayloadAfterRestore()).isEqualTo(fixture.logicalMachine());
			assertThat(freshH23Probe.reenterResults()).contains(ResultType.ACCEPTED);
			assertThat(freshH23Probe.activeAfterReenter()).containsExactlyInAnyOrder("S2", "S23", "S231");
			assertThat(freshH23Probe.reenterActionCounts()).isEqualTo(Map.of("S23", 1, "S231", 1));
			assertThat(freshH23Probe.nextEventResults()).contains(ResultType.ACCEPTED);
			assertThat(freshH23Probe.activeAfterNextEvent()).containsExactlyInAnyOrder("S2", "S23", "S231_DONE");
			assertThat(freshH23Probe.nextEventActionCounts()).isEqualTo(Map.of("S231_DONE", 1));

			assertReusedProbe(reusedH23Probe, fixture.logicalMachine(), H23_S231, H23_S232);
		} finally {
			for (var h : List.of(origin, preRollbackControlH2, preRollbackControlH23,
					freshH2, reusedH2, freshH23, reusedH23)) {
				h.machine.stopReactively().block();
			}
		}
	}
}
