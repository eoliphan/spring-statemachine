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
package org.springframework.statemachine.data;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.Lifecycle;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.StateMachineEventResult.ResultType;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.config.configurers.StateConfigurer.History;
import org.springframework.statemachine.persist.StateMachineRuntimePersister;
import org.springframework.statemachine.service.DefaultStateMachineService;

import reactor.core.publisher.Mono;

/**
 * Implementations supply an isolated persister, record each attempted write
 * before delegating it, and clean up only the two generated keys.
 */
public abstract class AcquisitionContract {

	protected final String id = UUID.randomUUID().toString();
	protected final String other = UUID.randomUUID().toString();
	private final List<String> effects = new CopyOnWriteArrayList<>();
	private final List<DefaultStateMachineService<String, String>> services = new ArrayList<>();
	private StateMachineRuntimePersister<String, String, String> store;

	@FunctionalInterface
	protected interface MachineDefinition {
		void configure(StateMachineBuilder.Builder<String, String> builder) throws Exception;
	}

	protected abstract StateMachineRuntimePersister<String, String, String> openStore();

	protected abstract void closeStore();

	protected final void recordWrite(String key, String state) {
		effects.add(key + "=" + state);
	}

	protected final DefaultStateMachineService<String, String> serviceFor(MachineDefinition definition)
			throws Exception {
		var builder = StateMachineBuilder.<String, String>builder();
		builder.configureConfiguration().withConfiguration().autoStartup(true)
				.and().withPersistence().runtimePersister(store);
		definition.configure(builder);
		var created = new DefaultStateMachineService<>(builder.createFactory(), store);
		services.add(created);
		return created;
	}

	@BeforeEach
	void configure() {
		store = openStore();
	}

	@AfterEach
	void cleanup() {
		try {
			for (var service : services) {
				service.releaseStateMachine(id);
				service.releaseStateMachine(other);
			}
		} finally {
			services.clear();
			closeStore();
		}
	}

	private DefaultStateMachineService<String, String> flatService() throws Exception {
		return serviceFor(builder -> {
			builder.configureStates().withStates().initial("A", context -> effects.add("initial")).state("B");
			builder.configureTransitions().withExternal().source("A").target("B").event("next");
		});
	}

	private List<ResultType> send(StateMachine<String, String> machine, String event) {
		return machine.sendEvent(Mono.just(MessageBuilder.withPayload(event).build()))
				.concatMap(result -> result.complete().thenReturn(result.getResultType()))
				.collectList()
				.block(Duration.ofSeconds(5));
	}

	private void advance(StateMachine<String, String> machine) throws Exception {
		assertThat(send(machine, "next")).containsExactly(ResultType.ACCEPTED);
		assertThat(machine.getState().getId()).isEqualTo("B");
		assertThat(store.read(id).getState()).isEqualTo("B");
		assertThat(effects).containsExactly("initial", id + "=A", id + "=B");
	}

	@Test
	void reacquireRestoresBeforeAutoStart() throws Exception {
		var service = flatService();
		var original = service.acquireStateMachine(id);
		assertThat(effects).containsExactly("initial", id + "=A");
		advance(original);
		service.releaseStateMachine(id);
		effects.clear();

		var restored = service.acquireStateMachine(id);
		assertThat(restored).isNotSameAs(original);
		assertThat(effects).isEmpty();
		assertThat(((Lifecycle) restored).isRunning()).isTrue();
		assertThat(restored.getState().getId()).isEqualTo("B");
		assertThat(store.read(id).getState()).isEqualTo("B");
	}

	@Test
	void deferredStartupKeepsMissingAndExistingRecordsIndependent() throws Exception {
		var service = flatService();
		var missing = service.acquireStateMachine(id, false);
		assertThat(((Lifecycle) missing).isRunning()).isFalse();
		assertThat(store.read(id)).isNull();
		assertThat(effects).isEmpty();
		assertThat(service.acquireStateMachine(id)).isSameAs(missing);
		assertThat(effects).containsExactly("initial", id + "=A");
		advance(missing);
		service.releaseStateMachine(id);
		effects.clear();

		var existing = service.acquireStateMachine(id, false);
		assertThat(((Lifecycle) existing).isRunning()).isFalse();
		assertThat(existing.getState().getId()).isEqualTo("B");
		assertThat(service.acquireStateMachine(id)).isSameAs(existing);
		assertThat(((Lifecycle) existing).isRunning()).isTrue();
		assertThat(effects).isEmpty();
		service.acquireStateMachine(other);
		assertThat(effects).containsExactly("initial", other + "=A");
		assertThat(store.read(other).getState()).isEqualTo("A");
		assertThat(store.read(id).getState()).isEqualTo("B");
		assertThat(store.read(other).getId()).isEqualTo(other);
		assertThat(store.read(id).getId()).isEqualTo(id);
	}

	@Test
	void reacquireRestoresThreeLevelNonInitialLeaf() throws Exception {
		var nested = serviceFor(builder -> {
			builder.configureStates()
					.withStates()
						.initial("S0", context -> effects.add("S0"))
					.and().withStates()
						.parent("S0")
						.initial("S1", context -> effects.add("S1"))
						.stateEntry("S2", context -> effects.add("S2"))
					.and().withStates()
						.parent("S2")
						.initial("S21", context -> effects.add("S21"))
						.stateEntry("S22", context -> effects.add("S22"))
						.stateEntry("S23", context -> effects.add("S23"));
			builder.configureTransitions()
					.withExternal().source("S1").target("S2").event("enter")
					.and().withExternal().source("S21").target("S22").event("select")
					.and().withExternal().source("S22").target("S23").event("finish");
		});

		var original = nested.acquireStateMachine(id);
		assertThat(original.getState().getIds()).containsExactlyInAnyOrder("S0", "S1");
		assertThat(send(original, "enter")).contains(ResultType.ACCEPTED);
		assertThat(original.getState().getIds()).containsExactlyInAnyOrder("S0", "S2", "S21");
		assertThat(send(original, "finish")).containsOnly(ResultType.DENIED);
		assertThat(original.getState().getIds()).containsExactlyInAnyOrder("S0", "S2", "S21");
		assertThat(send(original, "select")).contains(ResultType.ACCEPTED);
		assertThat(original.getState().getIds()).containsExactlyInAnyOrder("S0", "S2", "S22");

		var saved = store.read(id);
		assertThat(saved).isNotNull();
		assertThat(saved.getId()).isEqualTo(id);
		assertThat(saved.getState()).isEqualTo("S22");

		nested.releaseStateMachine(id);
		effects.clear();

		var stored = store.read(id);
		assertThat(stored).isNotNull();
		assertThat(stored.getId()).isEqualTo(id);
		assertThat(stored.getState()).isEqualTo("S22");

		var restored = nested.acquireStateMachine(id);
		assertThat(restored).isNotSameAs(original);
		assertThat(((Lifecycle) restored).isRunning()).isTrue();
		assertThat(effects).isEmpty();
		assertThat(restored.getState().getIds()).containsExactlyInAnyOrder("S0", "S2", "S22");

		assertThat(send(restored, "finish")).contains(ResultType.ACCEPTED);
		assertThat(restored.getState().getIds()).containsExactlyInAnyOrder("S0", "S2", "S23");
		assertThat(effects).containsExactly(id + "=S23", "S23");

		var after = store.read(id);
		assertThat(after).isNotNull();
		assertThat(after.getId()).isEqualTo(id);
		assertThat(after.getState()).isEqualTo("S23");
	}

	@Test
	void reacquireRestoresPopulatedShallowHistory() throws Exception {
		var history = serviceFor(builder -> {
			builder.configureStates()
					.withStates()
						.initial("S1", context -> effects.add("S1"))
						.state("S2")
						.state("S3")
					.and().withStates()
						.parent("S2")
						.initial("S21")
						.state("S22")
						.history("H2", History.SHALLOW);
			builder.configureTransitions()
					.withExternal().source("S1").target("S22").event("open")
					.and().withExternal().source("S2").target("S3").event("leave")
					.and().withExternal().source("S3").target("H2").event("reenter");
		});

		var original = history.acquireStateMachine(id);
		assertThat(original.getState().getIds()).containsExactly("S1");
		assertThat(send(original, "open")).contains(ResultType.ACCEPTED);
		assertThat(original.getState().getIds()).containsExactlyInAnyOrder("S2", "S22");
		assertThat(send(original, "leave")).contains(ResultType.ACCEPTED);
		assertThat(original.getState().getIds()).containsExactly("S3");

		var saved = store.read(id);
		assertThat(saved).isNotNull();
		assertThat(saved.getId()).isEqualTo(id);
		assertThat(saved.getState()).isEqualTo("S3");
		assertThat(saved.getHistoryStates()).containsExactlyEntriesOf(Map.of("S2", "S22"));

		history.releaseStateMachine(id);
		effects.clear();

		var stored = store.read(id);
		assertThat(stored).isNotNull();
		assertThat(stored.getId()).isEqualTo(id);
		assertThat(stored.getState()).isEqualTo("S3");
		assertThat(stored.getHistoryStates()).containsExactlyEntriesOf(Map.of("S2", "S22"));

		var restored = history.acquireStateMachine(id);
		assertThat(restored).isNotSameAs(original);
		assertThat(((Lifecycle) restored).isRunning()).isTrue();
		assertThat(effects).isEmpty();
		assertThat(restored.getState().getIds()).containsExactly("S3");

		assertThat(send(restored, "reenter")).contains(ResultType.ACCEPTED);
		assertThat(restored.getState().getIds()).containsExactlyInAnyOrder("S2", "S22");
	}
}
