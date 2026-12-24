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
package org.springframework.statemachine;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.GenericMessage;
import org.springframework.statemachine.StateMachineEventResult.ResultType;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.config.StateMachineBuilder.Builder;
import org.springframework.statemachine.region.RegionExecutionPolicy;

import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/**
 * Tests that each deferred event occurrence takes effect at most once, however
 * many sends recall it. Every message carries an occurrence id, and transition
 * actions record the id they receive.
 * <p>
 * The flat machine defers <code>E2</code> in <code>S1</code> and handles it in
 * <code>S2</code>. <code>HOLD</code> starts asynchronous work, so that later
 * triggers wait in the queue until {@link #release()} is called.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class EventDeferRecallTests {

	private static final Duration LIMIT = Duration.ofSeconds(5);
	private static final String OCCURRENCE = "occurrence";

	private final List<String> effects = new CopyOnWriteArrayList<>();
	private final Sinks.One<Void> hold = Sinks.one();
	private final Sinks.One<Void> hold2 = Sinks.one();

	@Test
	void ordinaryRecallTakesEffectOnce() throws Exception {
		StateMachine<String, String> machine = flatMachine();

		assertThat(send(machine, "E2", "deferred")).containsExactly(ResultType.DEFERRED);
		send(machine, "E1", "first");
		assertThat(effects).containsExactly("deferred");

		send(machine, "E1", "second");
		send(machine, "PING", "third");
		assertThat(effects).containsExactly("deferred");
	}

	@Test
	void occurrencesWithEqualPayloadsEachTakeEffectOnce() throws Exception {
		StateMachine<String, String> machine = flatMachine();

		send(machine, "E2", "deferred1");
		send(machine, "E2", "deferred2");
		send(machine, "E1", "first");
		assertThat(effects).containsExactly("deferred1");
		send(machine, "E1", "second");
		send(machine, "E1", "third");
		assertThat(effects).containsExactly("deferred1", "deferred2");
	}

	@Test
	void recallQueuedWhileStillDeferredTakesEffectOnce() throws Exception {
		StateMachine<String, String> machine = flatMachine();

		send(machine, "E2", "deferred");
		send(machine, "HOLD", "hold");
		// E1 waits behind HOLD, so the machine is still in S1 when this send recalls E2
		send(machine, "E1", "first");
		assertThat(effects).isEmpty();

		release();
		assertThat(effects).containsExactly("deferred");
		assertThat(machine.getState().getId()).isEqualTo("S1");

		// a retained copy would be recalled here
		send(machine, "E1", "second");
		assertThat(effects).containsExactly("deferred");
		assertThat(machine.getState().getId()).isEqualTo("S2");
	}

	@Test
	void concurrentRecallTakesEffectOnce() throws Exception {
		StateMachine<String, String> machine = flatMachine();
		Gate first = new Gate("recall-first");
		Gate second = new Gate("recall-second");
		sendMessage(machine, new GatedMessage("E2", "deferred", first, second));

		// both senders see the same retained occurrence in S2 before either acts on it
		CompletableFuture<List<StateMachineEventResult<String, String>>> firstSend = first
				.run(() -> sendMessage(machine, message("E1", "first")));
		first.awaitArrival();
		assertThat(machine.getState().getId()).isEqualTo("S2");
		CompletableFuture<List<StateMachineEventResult<String, String>>> secondSend = second
				.run(() -> sendMessage(machine, message("PING", "second")));
		second.awaitArrival();

		first.open();
		List<StateMachineEventResult<String, String>> firstResults = firstSend.get(5, TimeUnit.SECONDS);
		assertThat(effects).containsExactly("deferred");
		assertThat(machine.getState().getId()).isEqualTo("S1");

		// return to S2, where a second copy could act
		send(machine, "E1", "third");
		second.open();
		List<StateMachineEventResult<String, String>> secondResults = secondSend.get(5, TimeUnit.SECONDS);
		assertThat(effects).containsExactly("deferred");
		assertThat(machine.getState().getId()).isEqualTo("S2");

		// the recall does not show in the outcome of either sender
		assertThat(firstResults).extracting(StateMachineEventResult::getResultType).containsExactly(ResultType.ACCEPTED);
		assertThat(secondResults).extracting(StateMachineEventResult::getResultType).containsExactly(ResultType.ACCEPTED);
		assertThat(firstResults.get(0).getMessage().getHeaders().get(OCCURRENCE)).isEqualTo("first");
		assertThat(secondResults.get(0).getMessage().getHeaders().get(OCCURRENCE)).isEqualTo("second");
		assertCompletes(firstResults);
		assertCompletes(secondResults);
	}

	@Test
	void recalledOccurrenceDeferredAgainBeforeDispatchIsKept() throws Exception {
		Builder<String, String> builder = StateMachineBuilder.builder();
		builder.configureStates()
			.withStates().initial("S1").state("S1", "E2").stateEntryFunction("S2", c -> hold.asMono());
		builder.configureTransitions()
			.withExternal().source("S1").target("S2").event("E1")
			.and()
			.withExternal().source("S2").target("S1").event("E2").action(this::record);
		StateMachine<String, String> machine = start(builder);

		send(machine, "E2", "deferred1");
		send(machine, "E2", "deferred2");
		// the entry action of S2 is still in progress, so both are recalled in S2 and wait
		send(machine, "E1", "first");
		assertThat(machine.getState().getId()).isEqualTo("S2");
		assertThat(effects).isEmpty();
		release();

		// the first one leads back to S1, which defers the second one again
		assertThat(effects).containsExactly("deferred1");
		assertThat(machine.getState().getId()).isEqualTo("S1");
		send(machine, "E1", "last");
		assertThat(effects).containsExactly("deferred1", "deferred2");
	}

	@Test
	void freshOccurrenceDeferredBeforeDispatchTakesEffectAtMostOnce() throws Exception {
		StateMachine<String, String> machine = flatMachine();
		send(machine, "E1", "first");
		send(machine, "HOLD2", "hold2");

		// both are accepted in S2, but fresh1 leads to S1 before fresh2 is dispatched
		assertThat(send(machine, "E2", "fresh1")).containsExactly(ResultType.ACCEPTED);
		assertThat(send(machine, "E2", "fresh2")).containsExactly(ResultType.ACCEPTED);
		assertThat(hold2.tryEmitEmpty().isSuccess()).isTrue();
		assertThat(effects).containsExactly("fresh1");

		// fresh2 was accepted and not deferred, so there is nothing to recall
		send(machine, "E1", "second");
		send(machine, "PING", "third");
		assertThat(effects).containsExactly("fresh1");
	}

	@Test
	void freshOccurrenceDeferredBeforeQueueingTakesEffectOnce() throws Exception {
		StateMachine<String, String> machine = flatMachine();
		send(machine, "E1", "first");

		// accepted in S2, then the machine moves to S1 before the event is queued
		Gate gate = new Gate("fresh");
		CompletableFuture<List<StateMachineEventResult<String, String>>> freshSend = gate
				.run(() -> sendMessage(machine, new GatedMessage("E2", "fresh", gate)));
		gate.awaitArrival();
		send(machine, "E2", "other");
		assertThat(machine.getState().getId()).isEqualTo("S1");
		send(machine, "HOLD", "hold");
		send(machine, "E1", "second");
		gate.open();
		assertThat(freshSend.get(5, TimeUnit.SECONDS)).extracting(StateMachineEventResult::getResultType)
				.containsExactly(ResultType.ACCEPTED);
		assertThat(effects).containsExactly("other");

		// E1 is dispatched first, so the fresh event reaches S2
		release();
		assertThat(effects).containsExactly("other", "fresh");
		send(machine, "E1", "third");
		assertThat(effects).containsExactly("other", "fresh");
	}

	@Test
	void recallDoesNotOverrideDeferralOfNestedState() throws Exception {
		Builder<String, String> builder = StateMachineBuilder.builder();
		builder.configureStates()
			.withStates().initial("P").state("Q")
			.and()
			.withStates().parent("P").initial("P1").state("P1", "E2").state("P2");
		builder.configureTransitions()
			.withExternal().source("P").target("Q").event("E2").action(this::record)
			.and()
			.withInternal().source("P").event("PING")
			.and()
			.withExternal().source("P1").target("P2").event("NEXT");
		StateMachine<String, String> machine = start(builder);

		assertThat(send(machine, "E2", "deferred")).containsExactly(ResultType.DEFERRED);
		send(machine, "PING", "first");
		assertThat(effects).isEmpty();
		assertThat(machine.getState().getIds()).containsExactly("P", "P1");

		send(machine, "NEXT", "second");
		send(machine, "PING", "third");
		assertThat(effects).containsExactly("deferred");
		assertThat(machine.getState().getIds()).containsExactly("Q");
	}

	@Test
	void recallTakesEffectOncePerRegionWithSequentialExecution() throws Exception {
		assertRecallTakesEffectOncePerRegion(RegionExecutionPolicy.SEQUENTIAL);
	}

	@Test
	void recallTakesEffectOncePerRegionWithParallelExecution() throws Exception {
		assertRecallTakesEffectOncePerRegion(RegionExecutionPolicy.PARALLEL);
	}

	private void assertRecallTakesEffectOncePerRegion(RegionExecutionPolicy policy) throws Exception {
		Builder<String, String> builder = StateMachineBuilder.builder();
		builder.configureConfiguration().withConfiguration().regionExecutionPolicy(policy);
		// the third region does not defer E2, so each of the others retains its own copy
		builder.configureStates()
			.withStates().initial("P")
			.and()
			.withStates().parent("P").initial("A1").state("A1", "E2").state("A2")
			.and()
			.withStates().parent("P").initial("B1").state("B1", "E2").state("B2")
			.and()
			.withStates().parent("P").initial("C1");
		// transitions belong to the regions, so each region processes them on its own
		builder.configureTransitions()
			.withExternal().state("P").source("A1").target("A2").event("E1")
			.and()
			.withExternal().state("P").source("A2").target("A1").event("E2").action(c -> effects.add("A " + occurrence(c)))
			.and()
			.withExternal().state("P").source("A1").target("A1").event("HOLD").actionFunction(c -> hold.asMono())
			.and()
			.withExternal().state("P").source("B1").target("B2").event("E1")
			.and()
			.withExternal().state("P").source("B2").target("B1").event("E2").action(c -> effects.add("B " + occurrence(c)))
			.and()
			.withExternal().state("P").source("B1").target("B1").event("HOLD").actionFunction(c -> hold.asMono());
		StateMachine<String, String> machine = start(builder);

		assertThat(send(machine, "E2", "deferred")).filteredOn(ResultType.DEFERRED::equals).hasSize(2);
		send(machine, "HOLD", "hold");
		send(machine, "E1", "first");
		assertThat(effects).isEmpty();

		release();
		assertThat(effects).containsExactlyInAnyOrder("A deferred", "B deferred");
		send(machine, "E1", "second");
		assertThat(effects).containsExactlyInAnyOrder("A deferred", "B deferred");
		assertThat(machine.getState().getIds()).containsExactlyInAnyOrder("P", "A2", "B2", "C1");
	}

	private StateMachine<String, String> flatMachine() throws Exception {
		Builder<String, String> builder = StateMachineBuilder.builder();
		builder.configureStates()
			.withStates().initial("S1").state("S1", "E2").state("S2");
		builder.configureTransitions()
			.withExternal().source("S1").target("S2").event("E1")
			.and()
			.withInternal().source("S1").event("HOLD").actionFunction(c -> hold.asMono())
			.and()
			.withExternal().source("S2").target("S1").event("E2").action(this::record)
			.and()
			.withInternal().source("S2").event("HOLD2").actionFunction(c -> hold2.asMono())
			.and()
			.withInternal().source("S2").event("PING");
		return start(builder);
	}

	private static StateMachine<String, String> start(Builder<String, String> builder) {
		StateMachine<String, String> machine = builder.build();
		machine.startReactively().block(LIMIT);
		return machine;
	}

	private void record(StateContext<String, String> context) {
		effects.add(occurrence(context));
	}

	private static String occurrence(StateContext<String, String> context) {
		return (String) context.getMessageHeader(OCCURRENCE);
	}

	private void release() {
		assertThat(hold.tryEmitEmpty().isSuccess()).isTrue();
	}

	private static Message<String> message(String event, String occurrence) {
		return new GenericMessage<>(event, Map.of(OCCURRENCE, occurrence));
	}

	private static List<ResultType> send(StateMachine<String, String> machine, String event, String occurrence) {
		return sendMessage(machine, message(event, occurrence)).stream().map(StateMachineEventResult::getResultType)
				.toList();
	}

	private static List<StateMachineEventResult<String, String>> sendMessage(StateMachine<String, String> machine,
			Message<String> message) {
		return machine.sendEvent(Mono.just(message)).collectList().block(LIMIT);
	}

	private static void assertCompletes(List<StateMachineEventResult<String, String>> results) {
		results.forEach(result -> result.complete().block(LIMIT));
	}

	/**
	 * Stops one named thread the first time a state decides whether to defer a
	 * {@link GatedMessage}. The runtime has read the current state by then.
	 */
	private static class Gate {

		private final String name;
		private final CountDownLatch arrived = new CountDownLatch(1);
		private final CountDownLatch opened = new CountDownLatch(1);

		Gate(String name) {
			this.name = name;
		}

		<T> CompletableFuture<T> run(Supplier<T> action) {
			return CompletableFuture.supplyAsync(action, task -> {
				Thread thread = new Thread(task, name);
				thread.setDaemon(true);
				thread.start();
			});
		}

		void awaitArrival() throws InterruptedException {
			assertThat(arrived.await(5, TimeUnit.SECONDS)).as("%s reached the gate", name).isTrue();
		}

		void open() {
			opened.countDown();
		}

		void pass() {
			if (!Thread.currentThread().getName().equals(name) || arrived.getCount() == 0 || !decidingDeferral()) {
				return;
			}
			arrived.countDown();
			try {
				if (!opened.await(10, TimeUnit.SECONDS)) {
					throw new IllegalStateException(name + " was not released");
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(e);
			}
		}

		private static boolean decidingDeferral() {
			return StackWalker.getInstance()
					.walk(frames -> frames.limit(8).anyMatch(frame -> frame.getMethodName().equals("shouldDefer")));
		}
	}

	private static class GatedMessage extends GenericMessage<String> {

		private static final long serialVersionUID = 1L;
		private final transient Gate[] gates;

		GatedMessage(String event, String occurrence, Gate... gates) {
			super(event, Map.of(OCCURRENCE, occurrence));
			this.gates = gates;
		}

		@Override
		public String getPayload() {
			if (gates != null) {
				for (Gate gate : gates) {
					gate.pass();
				}
			}
			return super.getPayload();
		}
	}
}
