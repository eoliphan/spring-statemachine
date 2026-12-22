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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.Lifecycle;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.StateMachineEventResult;
import org.springframework.statemachine.config.StateMachineBuilder;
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
	private StateMachineRuntimePersister<String, String, String> store;
	private DefaultStateMachineService<String, String> service;

	protected abstract StateMachineRuntimePersister<String, String, String> openStore();

	protected abstract void closeStore();

	protected final void recordWrite(String key, String state) {
		effects.add(key + "=" + state);
	}

	@BeforeEach
	void configure() throws Exception {
		store = openStore();
		var builder = StateMachineBuilder.<String, String>builder();
		builder.configureConfiguration().withConfiguration().autoStartup(true)
				.and().withPersistence().runtimePersister(store);
		builder.configureStates().withStates().initial("A", context -> effects.add("initial")).state("B");
		builder.configureTransitions().withExternal().source("A").target("B").event("next");
		service = new DefaultStateMachineService<>(builder.createFactory(), store);
	}

	@AfterEach
	void cleanup() {
		try {
			if (service != null) {
				service.releaseStateMachine(id);
				service.releaseStateMachine(other);
			}
		} finally {
			closeStore();
		}
	}

	private void advance(StateMachine<String, String> machine) throws Exception {
		machine.sendEvent(Mono.just(MessageBuilder.withPayload("next").build()))
				.flatMap(StateMachineEventResult::complete).blockLast(Duration.ofSeconds(5));
		assertThat(machine.getState().getId()).isEqualTo("B");
		assertThat(store.read(id).getState()).isEqualTo("B");
		assertThat(effects).containsExactly("initial", id + "=A", id + "=B");
	}

	@Test
	void reacquireRestoresBeforeAutoStart() throws Exception {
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
}
