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
import static org.springframework.statemachine.TestUtils.doSendEventsAndConsumeAllWithComplete;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.springframework.messaging.Message;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.StateMachineContext;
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
			machine.startReactively().block();
			assertThat(store.read("order").getState()).isEqualTo("S1");
			doSendEventsAndConsumeAllWithComplete(machine, "open");
			assertThat(machine.getState().getIds()).containsExactlyInAnyOrder("S2", "S22");
			var child = ((AbstractState<String, String>) machine.getState()).getSubmachine();
			assertThat(remembered(child)).isEqualTo("S22");
			doSendEventsAndConsumeAllWithComplete(machine, "switch");
			assertThat(machine.getState().getIds()).containsExactlyInAnyOrder("S3", "S31");
			assertThat(remembered(child)).isEqualTo("S22");
			assertThat(store.calls).containsSubsequence("initial root [S1]", "write order S1 {}",
					"pre root [S1] -> S22", "write order S22 {}", "pre root [S2, S22] -> S3",
					"write order S3 {S2=S22}", "initial child [S31]");
			var latest = store.read("order");
			assertThat(latest.getId()).isEqualTo("order");
			// The final child write may lose S2's history (#15). Record it without blessing the loss.
			reporter.publishEntry("trace", store.calls.toString());
			reporter.publishEntry("fresh read", latest.getState() + " " + latest.getHistoryStates());
		} finally {
			machine.stopReactively().block();
		}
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
			new DefaultStateMachinePersister<>(store).persist(machine, "order");
			assertThat(store.read("order").getHistoryStates()).containsExactlyEntriesOf(history);
		} finally {
			machine.stopReactively().block();
		}
	}

	@Test
	void resetAcceptsImmutableEmptyAndKeyedHistory() throws Exception {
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

	private static class Trace extends AbstractPersistingStateMachineInterceptor<String, String, String>
			implements StateMachineRuntimePersister<String, String, String> {
		StateMachine<String, String> root;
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
			calls.add("pre " + (machine == this.root ? "root" : "child") + " "
					+ machine.getState().getIds() + " -> " + state.getId());
			super.preStateChange(state, message, transition, machine, root);
		}

		@Override
		public void postStateChange(State<String, String> state, Message<String> message,
				Transition<String, String> transition, StateMachine<String, String> machine,
				StateMachine<String, String> root) {
			if (transition != null && transition.getKind() == TransitionKind.INITIAL) {
				calls.add("initial " + (machine == this.root ? "root" : "child") + " " + machine.getState().getIds());
			}
			try {
				super.postStateChange(state, message, transition, machine, root);
			} catch (RuntimeException failure) {
				calls.add("post failure " + failure.getCause());
				throw failure;
			}
		}

		@Override
		public void write(StateMachineContext<String, String> context, String key) {
			records.put(key, context);
			calls.add("write " + key + " " + context.getState() + " " + context.getHistoryStates());
		}

		@Override
		public StateMachineContext<String, String> read(String key) {
			return records.get(key);
		}
	}
}
