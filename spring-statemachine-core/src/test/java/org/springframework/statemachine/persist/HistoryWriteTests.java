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
import static org.springframework.statemachine.TestUtils.doSendEventAndAssertProcessed;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.springframework.messaging.Message;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.StateMachineContext;
import org.springframework.statemachine.StateMachineEventResult.ResultType;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.config.configurers.StateConfigurer.History;
import org.springframework.statemachine.state.AbstractState;
import org.springframework.statemachine.state.HistoryPseudoState;
import org.springframework.statemachine.state.State;
import org.springframework.statemachine.support.AbstractStateMachine;
import org.springframework.statemachine.support.DefaultStateMachineContext;
import org.springframework.statemachine.support.StateMachineInterceptor;
import org.springframework.statemachine.transition.Transition;
import org.springframework.statemachine.transition.TransitionKind;

/**
 * Characterization tests for history writes and standalone readback (#13).
 * <p>
 * Records callback phase, executing machine, key, active configuration,
 * outgoing position and remembered history separately from independent store
 * reads. Ordinary characterization stays green without treating data loss or
 * unset-history exceptions as expected behavior; see
 * {@code docs/persistence-fixtures-and-replays.md} for the isolated #15 replay.
 */
class HistoryWriteTests {

	private final Trace store = new Trace();

	private StateMachine<String, String> machine(boolean declareHistory) throws Exception {
		var builder = StateMachineBuilder.<String, String>builder();
		builder.configureConfiguration().withConfiguration().machineId("order")
				.and().withPersistence().runtimePersister(store);
		var sibling = builder.configureStates().withStates().initial("S1").state("S2").state("S3")
				.and().withStates().parent("S2").initial("S21").state("S22").history("H2", History.SHALLOW)
				.and().withStates().parent("S3").initial("S31");
		if (declareHistory) {
			sibling.history("H3", History.SHALLOW);
		}
		builder.configureTransitions().withExternal().source("S1").target("S22").event("open")
				.and().withExternal().source("S2").target("S3").event("switch");
		return builder.build();
	}

	@Test
	void siblingWithUnsetHistory(TestReporter reporter) throws Exception {
		traceSibling(true, reporter);
	}

	@Test
	void siblingWithoutHistory(TestReporter reporter) throws Exception {
		traceSibling(false, reporter);
	}

	private void traceSibling(boolean declareHistory, TestReporter reporter) throws Exception {
		var machine = machine(declareHistory);
		store.root = machine;
		try {
			// Initial save: compare live initial configuration with an independent read.
			machine.startReactively().block();
			assertThat(machine.getState().getIds()).containsExactly("S1");
			var afterStart = store.read("order");
			assertThat(afterStart).isNotNull();
			assertThat(afterStart.getId()).isEqualTo("order");
			assertThat(afterStart.getState()).isEqualTo("S1");
			assertThat(afterStart.getHistoryStates()).isEmpty();
			assertThat(store.writes).containsExactly(
					new WriteRecord("initial", "root", "order", List.of("S1"), "S1", Map.of(),
							new ReadSnapshot("order", "S1", Map.of())));

			// Noninitial change: open S2/S22 so H2 remembers S22.
			int writesBeforeOpen = store.writes.size();
			doSendEventAndAssertProcessed(machine, "open", Map.of(machine, ResultType.ACCEPTED));
			assertThat(machine.getState().getIds()).containsExactlyInAnyOrder("S2", "S22");
			var s2Child = submachine(machine, "S2");
			assertThat(remembered(s2Child)).isEqualTo("S22");
			var openWrites = store.writes.subList(writesBeforeOpen, store.writes.size());
			assertThat(openWrites).anySatisfy(write -> {
				assertThat(write.phase()).isEqualTo("pre");
				assertThat(write.machine()).isEqualTo("root");
				assertThat(write.key()).isEqualTo("order");
				assertThat(write.activeConfiguration()).containsExactly("S1");
				assertThat(write.outgoingPosition()).isEqualTo("S22");
				assertThat(write.rememberedValues()).isEmpty();
			});
			var lastOpenOrderWrite = openWrites.stream()
					.filter(write -> "order".equals(write.key()))
					.reduce((first, second) -> second)
					.orElseThrow();
			var afterOpen = store.read("order");
			assertThat(afterOpen).isNotNull();
			assertThat(afterOpen.getId()).isEqualTo("order");
			assertThat(afterOpen.getState()).isEqualTo("S22");
			assertThat(afterOpen.getState()).isEqualTo(lastOpenOrderWrite.outgoingPosition());
			assertThat(afterOpen.getHistoryStates()).isEqualTo(lastOpenOrderWrite.rememberedValues());

			// Guard the S3 history marker configuration before switching.
			var s3Child = (AbstractStateMachine<String, String>) submachine(machine, "S3");
			if (declareHistory) {
				assertThat(s3Child.getHistoryState()).isNotNull();
				assertThat(remembered(s3Child)).isNull();
			} else {
				assertThat(s3Child.getHistoryState()).isNull();
			}

			// Sibling switch: S2 -> S3 with child initialization to S31.
			int writesBeforeSwitch = store.writes.size();
			int callsBeforeSwitch = store.calls.size();
			doSendEventAndAssertProcessed(machine, "switch",
					Map.of(s2Child, ResultType.DENIED, machine, ResultType.ACCEPTED));
			assertThat(machine.getState().getIds()).containsExactlyInAnyOrder("S3", "S31");
			assertThat(remembered(s2Child)).isEqualTo("S22");

			var switchWrites = List.copyOf(store.writes.subList(writesBeforeSwitch, store.writes.size()));
			var switchCalls = List.copyOf(store.calls.subList(callsBeforeSwitch, store.calls.size()));

			// Verify every successful write matched its immediate readback before any later write.
			assertImmediateReadbacksMatch(store.writes);

			// Enforce combined callback and write order without requiring a child write.
			assertThat(store.calls).containsSubsequence(
					"initial root [S1]",
					"write initial root order [S1] -> S1 {}",
					"pre root [S1] -> S22",
					"write pre root order [S1] -> S22 {}",
					"pre root [S2, S22] -> S3",
					"write pre root order [S2, S22] -> S3 {S2=S22}",
					"initial child [S31]");
			assertThat(switchCalls).containsSubsequence(
					"pre root [S2, S22] -> S3",
					"write pre root order [S2, S22] -> S3 {S2=S22}",
					"initial child [S31]");

			// 1. Root write containing S2 -> S22.
			assertThat(switchWrites).isNotEmpty();
			var rootSwitchWrite = switchWrites.get(0);
			assertThat(rootSwitchWrite.phase()).isEqualTo("pre");
			assertThat(rootSwitchWrite.machine()).isEqualTo("root");
			assertThat(rootSwitchWrite.key()).isEqualTo("order");
			assertThat(rootSwitchWrite.activeConfiguration()).containsExactlyInAnyOrder("S2", "S22");
			assertThat(rootSwitchWrite.outgoingPosition()).isEqualTo("S3");
			assertThat(rootSwitchWrite.rememberedValues()).containsEntry("S2", "S22");

			// 2. Later writes are child initialization saves of S31 or a complete root save.
			var subsequentWrites = switchWrites.subList(1, switchWrites.size());
			assertThat(subsequentWrites).allSatisfy(write -> {
				assertThat(write.key()).isEqualTo("order");
				assertThat(write.outgoingPosition()).isEqualTo("S31");
				if ("root".equals(write.machine())) {
					assertThat(write.rememberedValues()).containsEntry("S2", "S22");
				} else {
					assertThat(write.machine()).isEqualTo("child");
					assertThat(write.phase()).isEqualTo("initial");
					assertThat(write.activeConfiguration()).containsExactly("S31");
				}
			});
			var subsequentChildWrites = subsequentWrites.stream()
					.filter(write -> "child".equals(write.machine())).toList();

			// 3. Final independent fresh read must match the last successful write for key "order"
			// (isolated #15 replay additionally checks S31 and S2 -> S22).
			var lastOrderWrite = store.writes.stream()
					.filter(write -> "order".equals(write.key()))
					.reduce((first, second) -> second)
					.orElseThrow();
			var latest = store.read("order");
			assertThat(latest).isNotNull();
			assertThat(latest.getId()).isEqualTo("order");
			assertThat(latest.getState()).isEqualTo(lastOrderWrite.outgoingPosition());
			assertThat(latest.getHistoryStates()).isEqualTo(lastOrderWrite.rememberedValues());

			// Without H3 nothing prevents the final leaf from reaching the store.
			// Losing S2 -> S22 in that save stays isolated in the #15 replay.
			if (!declareHistory) {
				assertThat(latest.getState()).isEqualTo("S31");
			}

			reporter.publishEntry("rootSwitchWrite", rootSwitchWrite.toString());
			reporter.publishEntry("subsequentChildWrites", subsequentChildWrites.toString());
			reporter.publishEntry("switchCallbacks", switchCalls.toString());
			reporter.publishEntry("finalFreshRead",
					latest.getId() + " " + latest.getState() + " " + latest.getHistoryStates());
			reporter.publishEntry("liveConfiguration",
					machine.getState().getIds() + " S2->" + remembered(s2Child));
			reporter.publishEntry("fullTrace", store.calls.toString());
		} finally {
			machine.stopReactively().block();
		}
	}

	private static void assertImmediateReadbacksMatch(List<WriteRecord> writes) {
		assertThat(writes).isNotEmpty();
		assertThat(writes).allSatisfy(write -> {
			assertThat(write.immediateRead()).isNotNull();
			assertThat(write.immediateRead().id()).isEqualTo(write.key());
			assertThat(write.immediateRead().state()).isEqualTo(write.outgoingPosition());
			assertThat(write.immediateRead().historyStates()).isEqualTo(write.rememberedValues());
		});
	}

	private static StateMachine<String, String> submachine(StateMachine<String, String> machine, String stateId) {
		return ((AbstractState<String, String>) machine.getStates().stream()
				.filter(s -> stateId.equals(s.getId())).findFirst().orElseThrow()).getSubmachine();
	}

	private static String remembered(StateMachine<String, String> machine) {
		var marker = ((AbstractStateMachine<String, String>) machine).getHistoryState();
		var state = ((HistoryPseudoState<String, String>) marker).getState();
		return state == null ? null : state.getId();
	}

	@Test
	void populatedShallowHistorySurvivesAStandaloneWrite() throws Exception {
		var machine = machine(true);
		try {
			var history = Map.of("S2", "S22");
			var snapshot = new DefaultStateMachineContext<String, String>("S1", null, null, null, history, "order");
			machine.getStateMachineAccessor().withRegion().resetStateMachineReactively(snapshot).block();
			assertThat(machine.getState().getId()).isEqualTo("S1");
			assertThat(remembered(submachine(machine, "S2"))).isEqualTo("S22");

			new DefaultStateMachinePersister<>(store).persist(machine, "order");
			assertImmediateReadbacksMatch(store.writes);
			var saved = store.read("order");
			assertThat(saved).isNotNull();
			assertThat(saved.getId()).isEqualTo("order");
			assertThat(saved.getState()).isEqualTo("S1");
			assertThat(saved.getHistoryStates()).containsExactlyEntriesOf(history);
		} finally {
			machine.stopReactively().block();
		}
	}

	@Test
	void resetAcceptsImmutableEmptyHistory() throws Exception {
		var machine = machine(true);
		try {
			var snapshot = new DefaultStateMachineContext<String, String>("S1", null, null, null,
					Map.of(), "order");
			machine.getStateMachineAccessor().withRegion().resetStateMachineReactively(snapshot).block();
			assertThat(machine.getState().getId()).isEqualTo("S1");
			assertThat(remembered(submachine(machine, "S2"))).isNull();
		} finally {
			machine.stopReactively().block();
		}
	}

	@Test
	void resetAcceptsImmutableKeyedHistory() throws Exception {
		var machine = machine(true);
		try {
			var snapshot = new DefaultStateMachineContext<String, String>("S1", null, null, null,
					Map.of("S2", "S22"), "order");
			machine.getStateMachineAccessor().withRegion().resetStateMachineReactively(snapshot).block();
			assertThat(machine.getState().getId()).isEqualTo("S1");
			assertThat(remembered(submachine(machine, "S2"))).isEqualTo("S22");
		} finally {
			machine.stopReactively().block();
		}
	}

	@Test
	void resetAcceptsImmutableEmptyAndKeyedHistory() throws Exception {
		// Reset the same machine twice at S1: the second reset must still restore history.
		var machine = machine(true);
		try {
			var child = ((AbstractState<String, String>) machine.getStates().stream()
					.filter(s -> "S2".equals(s.getId())).findFirst().orElseThrow()).getSubmachine();
			for (var history : List.of(Map.<String, String>of(), Map.of("S2", "S22"))) {
				var snapshot = new DefaultStateMachineContext<String, String>("S1", null, null, null, history, "order");
				machine.getStateMachineAccessor().withRegion().resetStateMachineReactively(snapshot).block();
				assertThat(machine.getState().getId()).isEqualTo("S1");
				assertThat(remembered(child)).isEqualTo(history.get("S2"));
			}
		} finally {
			machine.stopReactively().block();
		}
	}

	private record CallbackContext(String phase, String machine, List<String> activeConfiguration) {
	}

	private record ReadSnapshot(String id, String state, Map<String, String> historyStates) {
	}

	private record WriteRecord(String phase, String machine, String key, List<String> activeConfiguration,
			String outgoingPosition, Map<String, String> rememberedValues, ReadSnapshot immediateRead) {
	}

	private static class Trace extends AbstractPersistingStateMachineInterceptor<String, String, String>
			implements StateMachineRuntimePersister<String, String, String> {
		StateMachine<String, String> root;
		final Deque<CallbackContext> activeCallbacks = new ArrayDeque<>();
		final List<WriteRecord> writes = new ArrayList<>();
		final List<String> calls = new ArrayList<>();
		final Map<String, StateMachineContext<String, String>> records = new HashMap<>();

		@Override
		public StateMachineInterceptor<String, String> getInterceptor() {
			return this;
		}

		@Override
		public void preStateChange(State<String, String> state, Message<String> message,
				Transition<String, String> transition, StateMachine<String, String> machine,
				StateMachine<String, String> root) {
			var actor = actorOf(machine);
			var active = activeIds(machine);
			calls.add("pre " + actor + " " + active + " -> " + state.getId());
			activeCallbacks.push(new CallbackContext("pre", actor, active));
			try {
				super.preStateChange(state, message, transition, machine, root);
			} finally {
				activeCallbacks.pop();
			}
		}

		@Override
		public void postStateChange(State<String, String> state, Message<String> message,
				Transition<String, String> transition, StateMachine<String, String> machine,
				StateMachine<String, String> root) {
			var actor = actorOf(machine);
			var active = activeIds(machine);
			boolean initial = transition != null && transition.getKind() == TransitionKind.INITIAL;
			if (initial) {
				calls.add("initial " + actor + " " + active);
			}
			activeCallbacks.push(new CallbackContext(initial ? "initial" : "post", actor, active));
			try {
				super.postStateChange(state, message, transition, machine, root);
			} catch (RuntimeException failure) {
				calls.add("post failure " + actor + " " + active + " " + failure.getCause());
				throw failure;
			} finally {
				activeCallbacks.pop();
			}
		}

		@Override
		public void write(StateMachineContext<String, String> context, String key) {
			var callback = activeCallbacks.peek();
			var phase = callback != null ? callback.phase() : "standalone";
			var actor = callback != null ? callback.machine() : "persister";
			var active = callback != null ? callback.activeConfiguration() : List.<String>of();
			var outgoingPosition = context.getState();
			var history = copyHistory(context.getHistoryStates());
			records.put(key, context);
			var stored = read(key);
			var readBack = stored == null ? null
					: new ReadSnapshot(stored.getId(), stored.getState(), copyHistory(stored.getHistoryStates()));
			writes.add(new WriteRecord(phase, actor, key, active, outgoingPosition, history, readBack));
			calls.add("write " + phase + " " + actor + " " + key + " " + active + " -> "
					+ outgoingPosition + " " + history);
		}

		@Override
		public StateMachineContext<String, String> read(String key) {
			return records.get(key);
		}

		private String actorOf(StateMachine<String, String> machine) {
			return machine == this.root ? "root" : "child";
		}

		private static List<String> activeIds(StateMachine<String, String> machine) {
			var state = machine.getState();
			return state == null ? List.of() : List.copyOf(state.getIds());
		}

		private static Map<String, String> copyHistory(Map<String, String> history) {
			if (history == null || history.isEmpty()) {
				return Map.of();
			}
			return Collections.unmodifiableMap(new LinkedHashMap<>(history));
		}
	}
}
