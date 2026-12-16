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
package org.springframework.statemachine.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.Lifecycle;
import org.springframework.statemachine.StateMachineContext;
import org.springframework.statemachine.StateMachineException;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.config.StateMachineFactory;
import org.springframework.statemachine.persist.AbstractPersistingStateMachineInterceptor;
import org.springframework.statemachine.persist.StateMachineRuntimePersister;
import org.springframework.statemachine.support.DefaultStateMachineContext;
import org.springframework.statemachine.support.StateMachineInterceptor;

class StateMachineServicePersistenceTests {

	private final Store store = new Store();
	private StateMachineFactory<String, String> factory;
	private DefaultStateMachineService<String, String> service;

	@BeforeEach
	void setUp() throws Exception {
		var builder = StateMachineBuilder.<String, String>builder();
		builder.configureConfiguration().withConfiguration().autoStartup(true)
				.and().withPersistence().runtimePersister(store);
		builder.configureStates().withStates().initial("A", context -> store.calls.add("initial")).state("B");
		builder.configureTransitions().withExternal().source("A").target("B").event("next");
		factory = builder.createFactory();
		service = new DefaultStateMachineService<>(factory, store);
	}

	@Test
	void restoresBeforeAnyInitialActionOrWrite() {
		var machine = service.acquireStateMachine("id");
		assertThat(store.calls).containsExactly("read id");
		assertThat(machine.getState().getId()).isEqualTo("B");
		assertThat(((Lifecycle) machine).isRunning()).isTrue();
	}

	@Test
	void initializesOnceWhenMissing() {
		store.saved = null;
		var machine = service.acquireStateMachine("id");
		assertThat(store.calls).containsExactly("read id", "initial", "write id A");
		assertThat(machine.getState().getId()).isEqualTo("A");
	}

	@Test
	void failedReadLeavesRecordUntouchedAndAllowsRetry() {
		store.failure = new IllegalStateException("unavailable");
		assertThatThrownBy(() -> service.acquireStateMachine("id"))
				.isInstanceOf(StateMachineException.class).hasCause(store.failure);
		assertThat(service.hasStateMachine("id")).isFalse();
		assertThat(store.calls).containsExactly("read id");
		store.failure = null;
		assertThat(service.acquireStateMachine("id").getState().getId()).isEqualTo("B");
	}

	@Test
	void defersStartOfRestoredMachine() {
		var machine = service.acquireStateMachine("id", false);
		assertThat(((Lifecycle) machine).isRunning()).isFalse();
		assertThat(service.acquireStateMachine("id")).isSameAs(machine);
		assertThat(machine.getState().getId()).isEqualTo("B");
		assertThat(store.calls).containsExactly("read id");
	}

	@Test
	void defersInitializationWhenMissing() {
		store.saved = null;
		var machine = service.acquireStateMachine("id", false);
		assertThat(((Lifecycle) machine).isRunning()).isFalse();
		assertThat(store.calls).containsExactly("read id");
		assertThat(service.acquireStateMachine("id")).isSameAs(machine);
		assertThat(store.calls).containsExactly("read id", "initial", "write id A");
	}

	@Test
	void inactiveSubmachineDoesNotOverwriteParentRecord() throws Exception {
		store.saved = new DefaultStateMachineContext<>("restored", null, null, null, null, "id");
		var parent = StateMachineBuilder.<String, String>builder();
		parent.configureStates().withStates().initial("start").state("nested", factory).state("restored");
		parent.configureTransitions().withExternal().source("start").target("nested").event("enter");
		var parentService = new DefaultStateMachineService<>(parent.createFactory(), store);

		var machine = parentService.acquireStateMachine("id");
		assertThat(store.calls).containsExactly("read id");
		assertThat(machine.getState().getId()).isEqualTo("restored");
	}

	@Test
	void directFactoryUseStillAutoStarts() {
		service.acquireStateMachine("id", false);
		var other = factory.getStateMachine("other");
		assertThat(((Lifecycle) other).isRunning()).isTrue();
		assertThat(other.getState().getId()).isEqualTo("A");
	}

	private static class Store extends AbstractPersistingStateMachineInterceptor<String, String, String>
			implements StateMachineRuntimePersister<String, String, String> {

		final List<String> calls = new ArrayList<>();
		StateMachineContext<String, String> saved = new DefaultStateMachineContext<>("B", null, null, null, null, "id");
		RuntimeException failure;

		@Override
		public void write(StateMachineContext<String, String> context, String id) {
			calls.add("write " + id + " " + context.getState());
			saved = context;
		}

		@Override
		public StateMachineContext<String, String> read(String id) {
			calls.add("read " + id);
			if (failure != null) {
				throw failure;
			}
			return saved;
		}

		@Override
		public StateMachineInterceptor<String, String> getInterceptor() {
			return this;
		}
	}
}
