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
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.springframework.context.Lifecycle;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.StateContext;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.StateMachineContext;
import org.springframework.statemachine.StateMachineEventResult.ResultType;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.config.configurers.StateConfigurer.History;
import org.springframework.statemachine.persist.DefaultStateMachinePersister;
import org.springframework.statemachine.persist.StateMachineRuntimePersister;
import org.springframework.statemachine.service.DefaultStateMachineService;
import org.springframework.statemachine.state.State;
import org.springframework.statemachine.support.StateMachineInterceptor;
import org.springframework.statemachine.transition.Transition;

import reactor.core.publisher.Mono;

/**
 * Implementations supply an isolated persister, record each attempted write
 * before delegating it, and clean up only the two generated keys.
 */
public abstract class AcquisitionContract {

	private final Log log = LogFactory.getLog(getClass());
	protected final String id = UUID.randomUUID().toString();
	protected final String other = UUID.randomUUID().toString();
	private final List<String> effects = new CopyOnWriteArrayList<>();
	private final List<DefaultStateMachineService<String, String>> services = new ArrayList<>();
	private final Map<String, Integer> interceptionAttempts = new ConcurrentHashMap<>();
	private final Map<String, Integer> completedInterceptions = new ConcurrentHashMap<>();
	private final Map<String, Integer> attemptedWrites = new ConcurrentHashMap<>();
	private final Map<String, Integer> failedWrites = new ConcurrentHashMap<>();
	private final Map<String, Integer> delegatedWrites = new ConcurrentHashMap<>();
	private final Map<String, Integer> entryEffects = new ConcurrentHashMap<>();
	private final List<String> trace = new CopyOnWriteArrayList<>();
	private volatile String failWriteDestination;
	private TestReporter reporter;
	private StateMachineRuntimePersister<String, String, String> store;

	@FunctionalInterface
	protected interface MachineDefinition {
		void configure(StateMachineBuilder.Builder<String, String> builder) throws Exception;
	}

	private record EventOutcome(ResultType resultType, String completion) {
	}

	protected abstract StateMachineRuntimePersister<String, String, String> openStore();

	protected abstract void closeStore();

	protected List<String> actualStoredKeys() {
		return List.of();
	}

	protected boolean honorsDistinctContextKey() {
		return true;
	}

	protected final void recordWrite(String key, String state) {
		String destination = String.valueOf(state);
		increment(attemptedWrites, destination);
		if (destination.equals(failWriteDestination)) {
			increment(failedWrites, destination);
			trace.add("write-failed:" + destination);
			throw new IllegalStateException("Injected write failure for destination " + destination);
		}
		increment(delegatedWrites, destination);
		trace.add("write-delegated:" + destination);
		effects.add(key + "=" + state);
	}

	private void failWriteFor(String destination) {
		failWriteDestination = destination;
	}

	private void clearWriteFailure() {
		failWriteDestination = null;
	}

	private void resetObservations() {
		interceptionAttempts.clear();
		completedInterceptions.clear();
		attemptedWrites.clear();
		failedWrites.clear();
		delegatedWrites.clear();
		entryEffects.clear();
		trace.clear();
	}

	private static void increment(Map<String, Integer> counts, String key) {
		counts.merge(key, 1, Integer::sum);
	}

	private static int count(Map<String, Integer> counts, String key) {
		return counts.getOrDefault(key, 0);
	}

	private void recordEntry(String state) {
		increment(entryEffects, state);
		trace.add("entry:" + state);
		effects.add("entry:" + state);
	}

	protected final DefaultStateMachineService<String, String> serviceFor(MachineDefinition definition)
			throws Exception {
		var observed = new ObservingRuntimePersister(store);
		var builder = StateMachineBuilder.<String, String>builder();
		builder.configureConfiguration().withConfiguration().autoStartup(true)
				.and().withPersistence().runtimePersister(observed);
		definition.configure(builder);
		var created = new DefaultStateMachineService<>(builder.createFactory(), observed);
		services.add(created);
		return created;
	}

	@BeforeEach
	void configure(TestReporter reporter) {
		this.reporter = reporter;
		clearWriteFailure();
		resetObservations();
		store = openStore();
	}

	@AfterEach
	void cleanup() {
		clearWriteFailure();
		try {
			for (var service : services) {
				service.releaseStateMachine(id);
				service.releaseStateMachine(other);
			}
		} finally {
			services.clear();
			resetObservations();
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

	private DefaultStateMachineService<String, String> vetoService() throws Exception {
		return serviceFor(builder -> {
			builder.configureStates()
					.withStates()
						.initial("S1")
						.stateEntry("S1", context -> recordEntry("S1"))
						.stateEntry("S2", context -> recordEntry("S2"))
						.stateEntry("S3", context -> recordEntry("S3"))
						.choice("C")
						.stateEntry("C1", context -> recordEntry("C1"))
						.stateEntry("C2", context -> recordEntry("C2"))
					.and().withStates()
						.parent("S2")
						.initial("S21")
						.stateEntry("S21", context -> recordEntry("S21"))
						.stateEntry("S22", context -> recordEntry("S22"))
						.history("H2", History.SHALLOW);
			builder.configureTransitions()
					.withExternal().source("S1").target("S3").event("ordinary")
					.and().withExternal().source("S1").target("C").event("choose")
					.and().withChoice().source("C")
						.first("C1", context -> "c1".equals(context.getMessageHeaders().get("route")))
						.last("C2")
					.and().withExternal().source("S1").target("S22").event("open")
					.and().withExternal().source("S2").target("S3").event("leave")
					.and().withExternal().source("S3").target("H2").event("reenter");
		});
	}

	private List<EventOutcome> sendWithOutcome(StateMachine<String, String> machine, Message<String> message) {
		return machine.sendEvent(Mono.just(message))
				.concatMap(result -> result.complete()
						.thenReturn(new EventOutcome(result.getResultType(), "completed"))
						.onErrorResume(error -> Mono.just(new EventOutcome(result.getResultType(),
								"error:" + error.getClass().getSimpleName() + ":" + error.getMessage()))))
				.collectList()
				.block(Duration.ofSeconds(5));
	}

	private static int totalCount(Map<String, Integer> counts) {
		return counts.values().stream().mapToInt(Integer::intValue).sum();
	}

	private static String formatHistory(Map<String, String> history) {
		if (history == null || history.isEmpty()) {
			return "{}";
		}
		var sorted = new TreeMap<String, String>();
		history.forEach((k, v) -> sorted.put(String.valueOf(k), String.valueOf(v)));
		return sorted.toString();
	}

	private void publishObservation(String path, String target,
			List<EventOutcome> outcomes, List<String> liveConfiguration,
			StateMachineContext<String, String> stored, String freshAcquisition,
			boolean establishedAfterVeto) {
		String independentRead = stored == null ? "null"
				: stored.getId() + " " + stored.getState() + " " + formatHistory(stored.getHistoryStates());
		String summary = String.format(
				"VETO_OBSERVATION store=%s path=%s target=%s interceptions=%s completedInterceptions=%s "
						+ "attemptedWrites=%s failedWrites=%s delegatedWrites=%s entryEffects=%s trace=%s "
						+ "eventResults=%s live=%s independentRead=[%s] freshAcquisition=%s establishedAfterVeto=%s",
				getClass().getSimpleName(), path, target, new TreeMap<>(interceptionAttempts),
				new TreeMap<>(completedInterceptions), new TreeMap<>(attemptedWrites), new TreeMap<>(failedWrites),
				new TreeMap<>(delegatedWrites), new TreeMap<>(entryEffects), trace, outcomes, liveConfiguration,
				independentRead, freshAcquisition, establishedAfterVeto);
		log.info(summary);
		if (reporter != null) {
			reporter.publishEntry("vetoObservation", summary);
		}
	}

	private StateMachine<String, String> reacquireAndPublish(DefaultStateMachineService<String, String> service,
			String path, String target, List<EventOutcome> outcomes, List<String> liveConfiguration,
			StateMachineContext<String, String> stored, boolean establishedAfterVeto) {
		String freshSummary = "unavailable";
		try {
			service.releaseStateMachine(id);
			var restored = service.acquireStateMachine(id);
			freshSummary = List.copyOf(restored.getState().getIds()).toString();
			return restored;
		} catch (RuntimeException | Error failure) {
			freshSummary = "error:" + failure.getClass().getSimpleName() + ":" + failure.getMessage();
			throw failure;
		} finally {
			publishObservation(path, target, outcomes, liveConfiguration, stored, freshSummary, establishedAfterVeto);
		}
	}

	@Test
	void ordinaryTransitionControlPersistsAndReacquires() throws Exception {
		var service = vetoService();
		var machine = service.acquireStateMachine(id);
		assertThat(machine.getState().getIds()).containsExactly("S1");
		assertThat(store.read(id).getState()).isEqualTo("S1");

		resetObservations();
		effects.clear();
		var outcomes = sendWithOutcome(machine, MessageBuilder.withPayload("ordinary").build());

		var live = List.copyOf(machine.getState().getIds());
		var stored = store.read(id);

		int writesBeforeAcquire = totalCount(attemptedWrites);
		int entriesBeforeAcquire = totalCount(entryEffects);
		var restored = reacquireAndPublish(service, "ordinary-control", "S3", outcomes, live, stored, false);
		var fresh = List.copyOf(restored.getState().getIds());

		assertThat(outcomes).containsExactly(new EventOutcome(ResultType.ACCEPTED, "completed"));
		assertThat(count(interceptionAttempts, "S3")).isEqualTo(1);
		assertThat(count(completedInterceptions, "S3")).isEqualTo(1);
		assertThat(count(attemptedWrites, "S3")).isEqualTo(1);
		assertThat(count(failedWrites, "S3")).isZero();
		assertThat(count(delegatedWrites, "S3")).isEqualTo(1);
		assertThat(count(entryEffects, "S3")).isEqualTo(1);
		assertThat(live).containsExactly("S3");
		assertThat(stored).isNotNull();
		assertThat(stored.getId()).isEqualTo(id);
		assertThat(stored.getState()).isEqualTo("S3");
		assertThat(restored).isNotSameAs(machine);
		assertThat(((Lifecycle) restored).isRunning()).isTrue();
		assertThat(fresh).containsExactly("S3");
		assertThat(totalCount(attemptedWrites)).isEqualTo(writesBeforeAcquire);
		assertThat(totalCount(entryEffects)).isEqualTo(entriesBeforeAcquire);
	}

	@Test
	void choiceTransitionControlPersistsAndReacquires() throws Exception {
		var service = vetoService();
		var machine = service.acquireStateMachine(id);
		assertThat(machine.getState().getIds()).containsExactly("S1");
		assertThat(store.read(id).getState()).isEqualTo("S1");

		resetObservations();
		effects.clear();
		var outcomes = sendWithOutcome(machine,
				MessageBuilder.withPayload("choose").setHeader("route", "c1").build());

		var live = List.copyOf(machine.getState().getIds());
		var stored = store.read(id);

		int writesBeforeAcquire = totalCount(attemptedWrites);
		int entriesBeforeAcquire = totalCount(entryEffects);
		var restored = reacquireAndPublish(service, "choice-control", "C1", outcomes, live, stored, false);
		var fresh = List.copyOf(restored.getState().getIds());

		assertThat(outcomes).containsExactly(new EventOutcome(ResultType.ACCEPTED, "completed"));
		assertThat(count(interceptionAttempts, "C1")).isEqualTo(1);
		assertThat(count(completedInterceptions, "C1")).isEqualTo(1);
		assertThat(count(interceptionAttempts, "C2")).isZero();
		assertThat(count(attemptedWrites, "C1")).isEqualTo(1);
		assertThat(count(failedWrites, "C1")).isZero();
		assertThat(count(delegatedWrites, "C1")).isEqualTo(1);
		assertThat(count(entryEffects, "C1")).isEqualTo(1);
		assertThat(count(entryEffects, "C2")).isZero();
		assertThat(live).containsExactly("C1");
		assertThat(stored).isNotNull();
		assertThat(stored.getId()).isEqualTo(id);
		assertThat(stored.getState()).isEqualTo("C1");
		assertThat(restored).isNotSameAs(machine);
		assertThat(((Lifecycle) restored).isRunning()).isTrue();
		assertThat(fresh).containsExactly("C1");
		assertThat(totalCount(attemptedWrites)).isEqualTo(writesBeforeAcquire);
		assertThat(totalCount(entryEffects)).isEqualTo(entriesBeforeAcquire);
	}

	@Test
	void historyTransitionControlInterceptsAndWritesResolvedTarget() throws Exception {
		var service = vetoService();
		var machine = service.acquireStateMachine(id);
		assertThat(machine.getState().getIds()).containsExactly("S1");
		assertThat(sendWithOutcome(machine, MessageBuilder.withPayload("open").build()))
				.contains(new EventOutcome(ResultType.ACCEPTED, "completed"));
		assertThat(machine.getState().getIds()).containsExactlyInAnyOrder("S2", "S22");
		assertThat(sendWithOutcome(machine, MessageBuilder.withPayload("leave").build()))
				.contains(new EventOutcome(ResultType.ACCEPTED, "completed"));
		assertThat(machine.getState().getIds()).containsExactly("S3");
		var beforeReenter = store.read(id);
		assertThat(beforeReenter).isNotNull();
		assertThat(beforeReenter.getState()).isEqualTo("S3");
		assertThat(beforeReenter.getHistoryStates()).containsExactlyEntriesOf(Map.of("S2", "S22"));

		resetObservations();
		effects.clear();
		var outcomes = sendWithOutcome(machine, MessageBuilder.withPayload("reenter").build());

		var live = List.copyOf(machine.getState().getIds());
		var stored = store.read(id);

		int writesBeforeAcquire = totalCount(attemptedWrites);
		int entriesBeforeAcquire = totalCount(entryEffects);
		var restored = reacquireAndPublish(service, "history-control", "S22", outcomes, live, stored, false);
		var fresh = List.copyOf(restored.getState().getIds());

		// Verify interception, successful root preStateChange return and live re-entry without asserting the child S21 overwrite as expected.
		assertThat(outcomes).contains(new EventOutcome(ResultType.ACCEPTED, "completed"));
		assertThat(count(interceptionAttempts, "S22")).isEqualTo(1);
		assertThat(count(completedInterceptions, "S22")).isEqualTo(1);
		assertThat(count(attemptedWrites, "S22")).isEqualTo(1);
		assertThat(count(failedWrites, "S22")).isZero();
		assertThat(count(delegatedWrites, "S22")).isEqualTo(1);
		assertThat(count(entryEffects, "S2")).isEqualTo(1);
		assertThat(count(entryEffects, "S22")).isEqualTo(1);
		assertThat(live).containsExactlyInAnyOrder("S2", "S22");
		assertThat(stored).isNotNull();
		assertThat(stored.getId()).isEqualTo(id);
		assertThat(restored).isNotSameAs(machine);
		assertThat(((Lifecycle) restored).isRunning()).isTrue();
		assertThat(totalCount(attemptedWrites)).isEqualTo(writesBeforeAcquire);
		assertThat(totalCount(entryEffects)).isEqualTo(entriesBeforeAcquire);
	}

	@Test
	void failedWriteVetoesOrdinaryTransition() throws Exception {
		var service = vetoService();
		var machine = service.acquireStateMachine(id);
		assertThat(machine.getState().getIds()).containsExactly("S1");
		assertThat(store.read(id).getState()).isEqualTo("S1");

		resetObservations();
		effects.clear();
		failWriteFor("S3");
		var outcomes = sendWithOutcome(machine, MessageBuilder.withPayload("ordinary").build());
		clearWriteFailure();

		var live = List.copyOf(machine.getState().getIds());
		var stored = store.read(id);

		int writesBeforeAcquire = totalCount(attemptedWrites);
		int entriesBeforeAcquire = totalCount(entryEffects);
		var restored = reacquireAndPublish(service, "ordinary-failed-write", "S3", outcomes, live, stored,
				live.contains("S3"));
		var fresh = List.copyOf(restored.getState().getIds());

		assertThat(outcomes).containsExactly(new EventOutcome(ResultType.ACCEPTED, "completed"));
		assertThat(count(interceptionAttempts, "S3")).isEqualTo(1);
		assertThat(completedInterceptions).isEmpty();
		assertThat(count(attemptedWrites, "S3")).isEqualTo(1);
		assertThat(count(failedWrites, "S3")).isEqualTo(1);
		assertThat(delegatedWrites).isEmpty();
		assertThat(count(entryEffects, "S3")).isZero();
		assertThat(live).containsExactly("S1");
		assertThat(stored).isNotNull();
		assertThat(stored.getId()).isEqualTo(id);
		assertThat(stored.getState()).isEqualTo("S1");
		assertThat(restored).isNotSameAs(machine);
		assertThat(((Lifecycle) restored).isRunning()).isTrue();
		assertThat(fresh).containsExactly("S1");
		assertThat(totalCount(attemptedWrites)).isEqualTo(writesBeforeAcquire);
		assertThat(totalCount(entryEffects)).isEqualTo(entriesBeforeAcquire);
	}

	@Test
	void failedWriteOnChoiceTargetLeavesStoreUnchanged() throws Exception {
		var service = vetoService();
		var machine = service.acquireStateMachine(id);
		assertThat(machine.getState().getIds()).containsExactly("S1");
		assertThat(store.read(id).getState()).isEqualTo("S1");

		resetObservations();
		effects.clear();
		failWriteFor("C1");
		var outcomes = sendWithOutcome(machine,
				MessageBuilder.withPayload("choose").setHeader("route", "c1").build());
		clearWriteFailure();

		var live = List.copyOf(machine.getState().getIds());
		var stored = store.read(id);

		int writesBeforeAcquire = totalCount(attemptedWrites);
		int entriesBeforeAcquire = totalCount(entryEffects);
		var restored = reacquireAndPublish(service, "choice-failed-write", "C1", outcomes, live, stored,
				live.contains("C1"));
		var fresh = List.copyOf(restored.getState().getIds());

		// Verify only store-integrity and interception invariants here; never assert a failed veto as correct.
		assertThat(outcomes).extracting(EventOutcome::resultType).containsExactly(ResultType.ACCEPTED);
		assertThat(count(interceptionAttempts, "C1")).isEqualTo(1);
		assertThat(count(completedInterceptions, "C1")).isZero();
		assertThat(count(attemptedWrites, "C1")).isEqualTo(1);
		assertThat(count(failedWrites, "C1")).isEqualTo(1);
		assertThat(delegatedWrites).isEmpty();
		assertThat(stored).isNotNull();
		assertThat(stored.getId()).isEqualTo(id);
		assertThat(stored.getState()).isEqualTo("S1");
		assertThat(restored).isNotSameAs(machine);
		assertThat(((Lifecycle) restored).isRunning()).isTrue();
		assertThat(fresh).containsExactly("S1");
		assertThat(totalCount(attemptedWrites)).isEqualTo(writesBeforeAcquire);
		assertThat(totalCount(entryEffects)).isEqualTo(entriesBeforeAcquire);
	}

	@Test
	void failedWriteOnHistoryTargetInterceptsAndFailsResolvedWrite() throws Exception {
		var service = vetoService();
		var machine = service.acquireStateMachine(id);
		assertThat(machine.getState().getIds()).containsExactly("S1");
		assertThat(sendWithOutcome(machine, MessageBuilder.withPayload("open").build()))
				.contains(new EventOutcome(ResultType.ACCEPTED, "completed"));
		assertThat(machine.getState().getIds()).containsExactlyInAnyOrder("S2", "S22");
		assertThat(sendWithOutcome(machine, MessageBuilder.withPayload("leave").build()))
				.contains(new EventOutcome(ResultType.ACCEPTED, "completed"));
		assertThat(machine.getState().getIds()).containsExactly("S3");
		var beforeReenter = store.read(id);
		assertThat(beforeReenter).isNotNull();
		assertThat(beforeReenter.getState()).isEqualTo("S3");
		assertThat(beforeReenter.getHistoryStates()).containsExactlyEntriesOf(Map.of("S2", "S22"));

		resetObservations();
		effects.clear();
		failWriteFor("S22");
		var outcomes = sendWithOutcome(machine, MessageBuilder.withPayload("reenter").build());
		clearWriteFailure();

		var live = List.copyOf(machine.getState().getIds());
		var stored = store.read(id);

		int writesBeforeAcquire = totalCount(attemptedWrites);
		int entriesBeforeAcquire = totalCount(entryEffects);
		var restored = reacquireAndPublish(service, "history-failed-write", "S22", outcomes, live, stored,
				live.contains("S22"));
		var fresh = List.copyOf(restored.getState().getIds());

		// Verify only interception and rejected-write invariants here; never assert a failed veto or S21 overwrite as correct.
		assertThat(outcomes).extracting(EventOutcome::resultType).contains(ResultType.ACCEPTED);
		assertThat(count(interceptionAttempts, "S22")).isEqualTo(1);
		assertThat(count(completedInterceptions, "S22")).isZero();
		assertThat(count(attemptedWrites, "S22")).isEqualTo(1);
		assertThat(count(failedWrites, "S22")).isEqualTo(1);
		assertThat(count(delegatedWrites, "S22")).isZero();
		assertThat(stored).isNotNull();
		assertThat(stored.getId()).isEqualTo(id);
		assertThat(restored).isNotSameAs(machine);
		assertThat(((Lifecycle) restored).isRunning()).isTrue();
		assertThat(totalCount(attemptedWrites)).isEqualTo(writesBeforeAcquire);
		assertThat(totalCount(entryEffects)).isEqualTo(entriesBeforeAcquire);
	}

	private static final String ORDER_PAYLOAD_KEY = "orderId";

	private DefaultStateMachineService<String, String> rollbackService(String initialOrderId) throws Exception {
		return serviceFor(builder -> {
			builder.configureStates()
					.withStates()
						.initial("S1", context -> context.getExtendedState().getVariables()
								.put(ORDER_PAYLOAD_KEY, initialOrderId))
						.stateEntry("S1", context -> recordEntry("S1"))
						.stateEntry("S2", context -> recordEntry("S2"))
						.stateEntry("S3", context -> recordEntry("S3"))
					.and().withStates()
						.parent("S2")
						.initial("S21")
						.stateEntry("S21", context -> recordEntry("S21"))
						.stateEntry("S21_DONE", context -> recordEntry("S21_DONE"))
						.stateEntry("S22", context -> recordEntry("S22"))
						.stateEntry("S22_DONE", context -> recordEntry("S22_DONE"))
						.stateEntry("S23", context -> recordEntry("S23"))
						.history("H2", History.SHALLOW)
					.and().withStates()
						.parent("S23")
						.initial("S231")
						.stateEntry("S231", context -> recordEntry("S231"))
						.stateEntry("S231_DONE", context -> recordEntry("S231_DONE"))
						.stateEntry("S232", context -> recordEntry("S232"))
						.stateEntry("S232_DONE", context -> recordEntry("S232_DONE"))
						.history("H23", History.SHALLOW);
			builder.configureTransitions()
					.withExternal().source("S1").target("S232").event("enterBranch")
					.and().withExternal().source("S232").target("S22").event("selectS22")
					.and().withExternal().source("S2").target("S3").event("leave")
					.and().withExternal().source("S3").target("S1").event("backToS1")
					.and().withExternal().source("S1").target("H2").event("reenterH2")
					.and().withExternal().source("S21").target("H23").event("reenterH23")
					.and().withExternal().source("S22").target("H23").event("reenterH23")
					.and().withExternal().source("S21").target("S21_DONE").event("advance")
					.and().withExternal().source("S22").target("S22_DONE").event("advance")
					.and().withExternal().source("S231").target("S231_DONE").event("advanceBranch")
					.and().withExternal().source("S232").target("S232_DONE").event("advanceBranch");
		});
	}

	private void seedRollbackLaterHistory(StateMachine<String, String> machine) {
		assertThat(send(machine, "enterBranch")).contains(ResultType.ACCEPTED);
		assertThat(machine.getState().getIds()).containsExactlyInAnyOrder("S2", "S23", "S232");
		assertThat(send(machine, "selectS22")).contains(ResultType.ACCEPTED);
		assertThat(machine.getState().getIds()).containsExactlyInAnyOrder("S2", "S22");
		assertThat(send(machine, "leave")).contains(ResultType.ACCEPTED);
		assertThat(machine.getState().getIds()).containsExactly("S3");
	}

	private static Object orderPayloadOf(StateMachineContext<String, String> context) {
		if (context == null || context.getExtendedState() == null || context.getExtendedState().getVariables() == null) {
			return null;
		}
		return context.getExtendedState().getVariables().get(ORDER_PAYLOAD_KEY);
	}

	private static Object orderPayloadOf(StateMachine<String, String> machine) {
		return machine.getExtendedState().getVariables().get(ORDER_PAYLOAD_KEY);
	}

	private static String formatContext(StateMachineContext<String, String> context) {
		if (context == null) {
			return "null";
		}
		return context.getId() + " " + context.getState() + " " + formatHistory(context.getHistoryStates())
				+ " orderId=" + orderPayloadOf(context);
	}

	/** One observed event: active states after it, and the entry actions that ran because of it. */
	private record Step(String event, Set<String> active, Map<String, Integer> entries) {
	}

	@FunctionalInterface
	private interface Restore {
		StateMachine<String, String> run() throws Exception;
	}

	private static Step step(String event, Set<String> active, String... entered) {
		var entries = new TreeMap<String, Integer>();
		for (var state : entered) {
			entries.put(state, 1);
		}
		return new Step(event, active, entries);
	}

	private static final List<String> H2_PATH = List.of("reenterH2", "advance");
	private static final List<String> H23_PATH = List.of("reenterH2", "reenterH23", "advanceBranch");

	// Written from rollbackService: unset history without a default transition enters the initial state of its region.
	private static final List<Step> UNSET_H2 = List.of(
			step("reenterH2", Set.of("S2", "S21"), "S2", "S21"),
			step("advance", Set.of("S2", "S21_DONE"), "S21_DONE"));
	private static final List<Step> UNSET_H23 = List.of(
			step("reenterH2", Set.of("S2", "S21"), "S2", "S21"),
			step("reenterH23", Set.of("S2", "S23", "S231"), "S23", "S231"),
			step("advanceBranch", Set.of("S2", "S23", "S231_DONE"), "S231_DONE"));

	// Written from rollbackService and seedRollbackLaterHistory: the later run leaves H2 at S22 and H23 at S232.
	private static final List<Step> LATER_H2 = List.of(
			step("reenterH2", Set.of("S2", "S22"), "S2", "S22"),
			step("advance", Set.of("S2", "S22_DONE"), "S22_DONE"));
	private static final List<Step> LATER_H23 = List.of(
			step("reenterH2", Set.of("S2", "S22"), "S2", "S22"),
			step("reenterH23", Set.of("S2", "S23", "S232"), "S23", "S232"),
			step("advanceBranch", Set.of("S2", "S23", "S232_DONE"), "S232_DONE"));

	// Initial states on the way to a remembered state. Whether their entry actions may run is an open question (#54).
	private static final Map<String, String> INITIAL_ENTRY = Map.of("reenterH2", "S21", "reenterH23", "S231");

	/**
	 * The only way these tests restore a machine. It clears every counter before the restore, then requires a silent
	 * restore of the expected state and order before the caller can send an event.
	 */
	private StateMachine<String, String> restoreSilently(String expectedState, String expectedOrderId, Restore restore)
			throws Exception {
		resetObservations();
		var machine = restore.run();
		assertThat(entryEffects).as("entry actions during restore").isEmpty();
		assertThat(attemptedWrites).as("writes during restore").isEmpty();
		assertThat(machine.getState().getIds()).containsExactly(expectedState);
		assertThat(orderPayloadOf(machine)).isEqualTo(expectedOrderId);
		return machine;
	}

	private List<Step> follow(StateMachine<String, String> machine, List<String> events) {
		var steps = new ArrayList<Step>();
		for (var event : events) {
			resetObservations();
			assertThat(send(machine, event)).as(event).contains(ResultType.ACCEPTED);
			steps.add(new Step(event, Set.copyOf(machine.getState().getIds()), new TreeMap<>(entryEffects)));
		}
		return steps;
	}

	/** Exact match, except that the entry action of the skipped initial state may also run once. */
	private static boolean matchesLater(Step actual, Step later) {
		var entries = new TreeMap<>(actual.entries());
		if (INITIAL_ENTRY.containsKey(actual.event())) {
			entries.remove(INITIAL_ENTRY.get(actual.event()), 1);
		}
		return new Step(actual.event(), actual.active(), entries).equals(later);
	}

	/**
	 * A reused machine must follow the restored record. Each history state may instead lead to the later state: that
	 * is the discrepancy of the #54 replay, and this check does not call it correct. Every other result fails. The
	 * last event starts in the state that the step before it reached.
	 */
	private static void assertRestoredOrLaterPath(List<Step> actual, List<Step> restored, List<Step> later) {
		int last = actual.size() - 1;
		boolean fromRestored = false;
		for (int i = 0; i < last; i++) {
			fromRestored = actual.get(i).equals(restored.get(i));
			assertThat(fromRestored || matchesLater(actual.get(i), later.get(i)))
					.as("%s follows %s or %s", actual.get(i), restored.get(i), later.get(i)).isTrue();
		}
		assertThat(actual.get(last)).isEqualTo((fromRestored ? restored : later).get(last));
	}

	@Test
	void completeSnapshotRollbackAcrossFreshAcquisitionAndReusedMachine() throws Exception {
		// Fixture: COMPLETE_SNAPSHOT of logical machine `orderId`, stored under `id`, saved at S1 with unset H2 and H23.
		String orderId = "order-" + UUID.randomUUID();
		var originService = rollbackService(orderId);
		// A different initial order shows that a recovered order comes from the store.
		var recoveryService = rollbackService("uninitialized-" + UUID.randomUUID());
		var persister = new DefaultStateMachinePersister<>(store);

		var reusedForH2 = originService.acquireStateMachine(id);
		var olderSnapshot = store.read(id);
		assertRecord(olderSnapshot, "S1", Map.of(), orderId);
		seedRollbackLaterHistory(reusedForH2);
		var laterRead = store.read(id);
		assertRecord(laterRead, "S3", Map.of("S2", "S22"), orderId);

		// Controls: without a rollback, the same later run is remembered by H2 and by H23.
		for (var control : Map.of(H2_PATH, LATER_H2, H23_PATH, LATER_H23).entrySet()) {
			originService.releaseStateMachine(id);
			store.write(olderSnapshot, id);
			var machine = restoreSilently("S1", orderId, () -> originService.acquireStateMachine(id));
			seedRollbackLaterHistory(machine);
			assertThat(send(machine, "backToS1")).contains(ResultType.ACCEPTED);
			var remembered = follow(machine, control.getKey());
			for (int i = 0; i < remembered.size(); i++) {
				assertThat(matchesLater(remembered.get(i), control.getValue().get(i)))
						.as("%s follows %s", remembered.get(i), control.getValue().get(i)).isTrue();
			}
		}

		originService.releaseStateMachine(id);
		store.write(olderSnapshot, id);
		var reusedForH23 = restoreSilently("S1", orderId, () -> originService.acquireStateMachine(id));
		seedRollbackLaterHistory(reusedForH23);
		originService.releaseStateMachine(id);

		// Roll back the stored record.
		store.write(olderSnapshot, id);
		var keysAfterRollback = actualStoredKeys();
		var rolledBack = store.read(id);
		assertThat(keysAfterRollback).hasSize(1);
		assertRecord(rolledBack, "S1", Map.of(), orderId);

		var freshH2 = follow(restoreSilently("S1", orderId, () -> recoveryService.acquireStateMachine(id)), H2_PATH);
		recoveryService.releaseStateMachine(id);
		store.write(olderSnapshot, id);
		var freshH23 = follow(restoreSilently("S1", orderId, () -> recoveryService.acquireStateMachine(id)), H23_PATH);
		recoveryService.releaseStateMachine(id);
		store.write(olderSnapshot, id);
		var reusedH2 = follow(restoreSilently("S1", orderId, () -> persister.restore(reusedForH2, id)), H2_PATH);
		reusedForH2.stopReactively().block();
		store.write(olderSnapshot, id);
		var reusedH23 = follow(restoreSilently("S1", orderId, () -> persister.restore(reusedForH23, id)), H23_PATH);
		reusedForH23.stopReactively().block();

		publishRollback("rollbackObservation", String.format(
				"scope=COMPLETE_SNAPSHOT logicalMachine=%s storageKey=%s keysAfterRollback=%s laterRead=[%s] "
						+ "independentReadAfterRollback=[%s] freshH2=%s freshH23=%s reusedH2=%s reusedH23=%s",
				orderId, id, keysAfterRollback, formatContext(laterRead), formatContext(rolledBack),
				freshH2, freshH23, reusedH2, reusedH23));

		assertThat(freshH2).isEqualTo(UNSET_H2);
		assertThat(freshH23).isEqualTo(UNSET_H23);
		assertRestoredOrLaterPath(reusedH2, UNSET_H2, LATER_H2);
		assertRestoredOrLaterPath(reusedH23, UNSET_H23, LATER_H23);
	}

	private void assertRecord(StateMachineContext<String, String> context, String state, Map<String, String> history,
			String orderId) {
		assertThat(context).isNotNull();
		assertThat(context.getId()).isEqualTo(id);
		assertThat(context.getState()).isEqualTo(state);
		assertThat(context.getHistoryStates()).isEqualTo(history);
		assertThat(orderPayloadOf(context)).isEqualTo(orderId);
	}

	private void publishRollback(String key, String detail) {
		String summary = "store=" + getClass().getSimpleName() + " " + detail;
		log.info(key + " " + summary);
		if (reporter != null) {
			reporter.publishEntry(key, summary);
		}
	}

	@Test
	void rollbackCheckpointUnderSeparateKeyRecordsStoreKeyHandling() throws Exception {
		// Fixture: COMPLETE_SNAPSHOT of logical machine `orderId`, saved at S1, written under checkpoint key `other`.
		String orderId = "order-" + UUID.randomUUID();
		var originService = rollbackService(orderId);
		var recoveryService = rollbackService("uninitialized-" + UUID.randomUUID());

		var original = originService.acquireStateMachine(id);
		var olderSnapshot = store.read(id);
		assertRecord(olderSnapshot, "S1", Map.of(), orderId);
		seedRollbackLaterHistory(original);
		assertRecord(store.read(id), "S3", Map.of("S2", "S22"), orderId);
		originService.releaseStateMachine(id);

		store.write(olderSnapshot, other);
		var keys = actualStoredKeys();
		var readId = store.read(id);
		var readOther = store.read(other);

		publishRollback("rollbackKeyObservation", String.format(
				"scope=COMPLETE_SNAPSHOT logicalMachine=%s storageKey=%s checkpointKey=%s actualKeys=%s "
						+ "readId=[%s] readOther=[%s]",
				orderId, id, other, keys, formatContext(readId), formatContext(readOther)));

		if (honorsDistinctContextKey() || readOther != null) {
			assertThat(keys).hasSize(2);
			assertRecord(readOther, "S1", Map.of(), orderId);
			assertRecord(readId, "S3", Map.of("S2", "S22"), orderId);
			restoreSilently("S3", orderId, () -> recoveryService.acquireStateMachine(id));
		}
		else {
			// The store has a key defect (#101) and wrote the checkpoint over the live record. Require only that the
			// checkpoint was not lost. The strict rule for this store is in the #54 replay.
			assertThat(keys).hasSize(1);
			assertRecord(readId, "S1", Map.of(), orderId);
			restoreSilently("S1", orderId, () -> recoveryService.acquireStateMachine(id));
		}
	}

	private final class ObservingRuntimePersister implements StateMachineRuntimePersister<String, String, String> {

		private final StateMachineRuntimePersister<String, String, String> delegate;

		private ObservingRuntimePersister(StateMachineRuntimePersister<String, String, String> delegate) {
			this.delegate = delegate;
		}

		@Override
		public void write(StateMachineContext<String, String> context, String contextObj) throws Exception {
			delegate.write(context, contextObj);
		}

		@Override
		public StateMachineContext<String, String> read(String contextObj) throws Exception {
			return delegate.read(contextObj);
		}

		@Override
		public StateMachineInterceptor<String, String> getInterceptor() {
			var interceptor = delegate.getInterceptor();
			return new StateMachineInterceptor<>() {

				@Override
				public Message<String> preEvent(Message<String> message, StateMachine<String, String> stateMachine) {
					return interceptor.preEvent(message, stateMachine);
				}

				@Override
				public void preStateChange(State<String, String> state, Message<String> message,
						Transition<String, String> transition, StateMachine<String, String> stateMachine,
						StateMachine<String, String> rootStateMachine) {
					String target = state == null ? "null" : state.getId();
					increment(interceptionAttempts, target);
					trace.add("pre:" + target);
					interceptor.preStateChange(state, message, transition, stateMachine, rootStateMachine);
					increment(completedInterceptions, target);
					trace.add("pre-returned:" + target);
				}

				@Override
				public void postStateChange(State<String, String> state, Message<String> message,
						Transition<String, String> transition, StateMachine<String, String> stateMachine,
						StateMachine<String, String> rootStateMachine) {
					interceptor.postStateChange(state, message, transition, stateMachine, rootStateMachine);
				}

				@Override
				public StateContext<String, String> preTransition(StateContext<String, String> stateContext) {
					return interceptor.preTransition(stateContext);
				}

				@Override
				public StateContext<String, String> postTransition(StateContext<String, String> stateContext) {
					return interceptor.postTransition(stateContext);
				}

				@Override
				public Exception stateMachineError(StateMachine<String, String> stateMachine, Exception exception) {
					return interceptor.stateMachineError(stateMachine, exception);
				}
			};
		}
	}
}
