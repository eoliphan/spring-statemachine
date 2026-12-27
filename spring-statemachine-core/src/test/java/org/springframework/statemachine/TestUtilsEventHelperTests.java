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
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.statemachine.TestUtils.doSendEventAndAssertFailed;
import static org.springframework.statemachine.TestUtils.doSendEventAndAssertProcessed;
import static org.springframework.statemachine.TestUtils.doSendEventAndAssertResults;
import static org.springframework.statemachine.TestUtils.doSendEventAndConsumeAll;
import static org.springframework.statemachine.TestUtils.doSendEventAndConsumeResultAsDenied;
import static org.springframework.statemachine.TestUtils.doSendEventsAndAssertFailed;
import static org.springframework.statemachine.TestUtils.doSendEventsAndAssertProcessed;
import static org.springframework.statemachine.TestUtils.doSendEventsAndAssertResults;
import static org.springframework.statemachine.TestUtils.doSendEventsAndConsumeAll;
import static org.springframework.statemachine.TestUtils.doSendEventsAndConsumeAllWithComplete;
import static org.springframework.statemachine.TestUtils.doStartAndAssert;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.function.ThrowingConsumer;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.StateMachineEventResult.ResultType;
import org.springframework.statemachine.action.Action;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.region.Region;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Tests that the event helpers of {@link TestUtils} fail for the outcome they exclude and pass for the
 * outcome they require.
 */
class TestUtilsEventHelperTests {

	private static final Class<StateMachineException> ERROR = StateMachineException.class;

	/** One helper overload. It sends "go", or "go" and "next" for several events. */
	private record Helper(String name, Consumer<StateMachine<String, String>> call) {
	}

	private static Stream<DynamicTest> each(Stream<Helper> helpers, ThrowingConsumer<Helper> test) {
		return DynamicTest.stream(helpers, Helper::name, test);
	}

	private static Stream<Helper> receipt() {
		return Stream.of(
				new Helper("receipt payload", m -> doSendEventAndConsumeAll(m, "go")),
				new Helper("receipt message", m -> doSendEventAndConsumeAll(m, message("go"))),
				new Helper("receipt events", m -> doSendEventsAndConsumeAll(m, "go", "next")));
	}

	private static Stream<Helper> denied() {
		return Stream.of(
				new Helper("denied payload", m -> doSendEventAndConsumeResultAsDenied(m, "go")),
				new Helper("denied message", m -> doSendEventAndConsumeResultAsDenied(m, message("go"))));
	}

	private static Stream<Helper> accepted() {
		return Stream.of(
				new Helper("results payload", m -> doSendEventAndAssertResults(m, "go", accepts(m))),
				new Helper("results message", m -> doSendEventAndAssertResults(m, message("go"), accepts(m))),
				new Helper("results events", m -> doSendEventsAndAssertResults(m, accepts(m), "go", "next")));
	}

	private static Stream<Helper> processed() {
		return Stream.of(
				new Helper("processed payload", m -> doSendEventAndAssertProcessed(m, "go")),
				new Helper("processed message", m -> doSendEventAndAssertProcessed(m, message("go"))),
				new Helper("processed payload results", m -> doSendEventAndAssertProcessed(m, "go", accepts(m))),
				new Helper("processed message results",
						m -> doSendEventAndAssertProcessed(m, message("go"), accepts(m))),
				new Helper("processed events", m -> doSendEventsAndAssertProcessed(m, "go", "next")));
	}

	private static Stream<Helper> failed() {
		return Stream.of(
				new Helper("failed payload", m -> doSendEventAndAssertFailed(m, "go", ERROR)),
				new Helper("failed message", m -> doSendEventAndAssertFailed(m, message("go"), ERROR)),
				new Helper("failed payload results", m -> doSendEventAndAssertFailed(m, "go", ERROR, accepts(m))),
				new Helper("failed message results",
						m -> doSendEventAndAssertFailed(m, message("go"), ERROR, accepts(m))),
				new Helper("failed events", m -> doSendEventsAndAssertFailed(m, ERROR, "go")));
	}

	private static Stream<Helper> all() {
		return Stream.of(receipt(), denied(), accepted(), processed(), failed()).flatMap(s -> s);
	}

	private static Stream<Helper> requiresAcceptance() {
		return Stream.of(accepted(), processed(), failed()).flatMap(s -> s);
	}

	private static Stream<Helper> passesOnSuccess() {
		return Stream.of(receipt(), accepted(), processed()).flatMap(s -> s);
	}

	@TestFactory
	Stream<DynamicTest> passesWhenProcessingSucceeds() {
		return each(passesOnSuccess(), helper -> {
			StateMachine<String, String> machine = machine(c -> {});
			helper.call().accept(machine);
			assertThat(machine.getState().getId()).isEqualTo(helper.name().endsWith("events") ? "S2" : "S1");
		});
	}

	@TestFactory
	Stream<DynamicTest> rejectsAnEmptyResult() {
		return each(all(), helper -> {
			assertThatThrownBy(() -> helper.call().accept(answering(Flux::empty))).isInstanceOf(AssertionError.class);
		});
	}

	@TestFactory
	Stream<DynamicTest> rejectsAnUnexpectedDenial() {
		return each(requiresAcceptance(), helper -> {
			StateMachine<String, String> machine = machineInS2();
			assertThatThrownBy(() -> helper.call().accept(machine)).isInstanceOf(AssertionError.class)
				.hasMessageContaining("DENIED");
			assertThat(machine.getState().getId()).isEqualTo("S2");
		});
	}

	@TestFactory
	Stream<DynamicTest> deniedHelpersRequireTheDenial() {
		return each(denied(), helper -> {
			helper.call().accept(machineInS2());
			StateMachine<String, String> accepting = machine(c -> {});
			assertThatThrownBy(() -> helper.call().accept(accepting)).isInstanceOf(AssertionError.class);
		});
	}

	@TestFactory
	Stream<DynamicTest> rejectsAFailedCompletionWithTheCorrectVisibleState() {
		return each(processed(), helper -> {
			StateMachine<String, String> machine = machine(failure());
			assertThatThrownBy(() -> helper.call().accept(machine)).isInstanceOf(AssertionError.class)
				.hasMessageContaining("Processing failed")
				.hasCauseInstanceOf(ERROR);
			assertThat(machine.getState().getId()).isEqualTo("S1");
		});
	}

	@TestFactory
	Stream<DynamicTest> failedHelpersRequireTheFailure() {
		return each(failed(), helper -> {
			helper.call().accept(machine(failure()));
			StateMachine<String, String> succeeding = machine(c -> {});
			assertThatThrownBy(() -> helper.call().accept(succeeding)).isInstanceOf(AssertionError.class)
				.hasMessageContaining("completion errors");
		});
	}

	@Test
	void failedHelpersRequireTheErrorType() throws Exception {
		StateMachine<String, String> machine = machine(failure());
		assertThatThrownBy(() -> doSendEventAndAssertFailed(machine, "go", IllegalArgumentException.class))
			.isInstanceOf(AssertionError.class);
		assertThat(doSendEventAndAssertFailed(machine(failure()), "go", ERROR)).hasMessageContaining("Execution error");
	}

	@Test
	void onlyTheLastOfSeveralEventsMayFail() throws Exception {
		StateMachine<String, String> machine = machine(failure());
		assertThatThrownBy(() -> doSendEventsAndAssertFailed(machine, ERROR, "go", "next"))
			.isInstanceOf(AssertionError.class)
			.hasMessageContaining("Processing failed");
		assertThat(machine.getState().getId()).isEqualTo("S1");
	}

	@Test
	void theLastOfSeveralEventsMustFail() throws Exception {
		StateMachine<String, String> machine = machine(failureOn("next"));
		assertThat(doSendEventsAndAssertFailed(machine, ERROR, "go", "next")).hasMessageContaining("Execution error");
		assertThat(machine.getState().getId()).isEqualTo("S2");

		StateMachine<String, String> succeeding = machine(c -> {});
		assertThatThrownBy(() -> doSendEventsAndAssertFailed(succeeding, ERROR, "go", "next"))
			.isInstanceOf(AssertionError.class)
			.hasMessageContaining("completion errors");
	}

	@Test
	void aLaterEventMayNotFail() throws Exception {
		StateMachine<String, String> machine = machine(failureOn("next"));
		assertThatThrownBy(() -> doSendEventsAndAssertProcessed(machine, "go", "next"))
			.isInstanceOf(AssertionError.class)
			.hasMessageContaining("Processing failed");
		StateMachine<String, String> streaming = machine(failureOn("next"));
		assertThatThrownBy(() -> doSendEventsAndConsumeAllWithComplete(streaming, "go", "next"))
			.isInstanceOf(AssertionError.class)
			.hasCauseInstanceOf(ERROR);
		doSendEventsAndConsumeAllWithComplete(machine(c -> {}), "go", "next");
	}

	@Test
	void eachOfSeveralEventsIsChecked() throws Exception {
		// The denied event comes first, last or between, so an accepted neighbour cannot hide it.
		for (String[] events : new String[][] { { "next", "go" }, { "go", "go" }, { "go", "go", "next" } }) {
			for (BiConsumer<StateMachine<String, String>, String[]> helper : severalEvents()) {
				StateMachine<String, String> machine = machine(c -> {});
				assertThatThrownBy(() -> helper.accept(machine, events)).isInstanceOf(AssertionError.class)
					.hasMessageContaining("DENIED");
			}
		}
		for (BiConsumer<StateMachine<String, String>, String[]> helper : severalEvents()) {
			StateMachine<String, String> machine = machine(c -> {});
			helper.accept(machine, new String[] { "go", "next" });
			assertThat(machine.getState().getId()).isEqualTo("S2");
			assertThatThrownBy(() -> helper.accept(machine, new String[0])).isInstanceOf(AssertionError.class);
		}
	}

	@Test
	void everyEventBeforeTheExpectedFailureIsChecked() throws Exception {
		StateMachine<String, String> machine = machine(failureOn("next"));
		assertThatThrownBy(() -> doSendEventsAndAssertFailed(machine, ERROR, "go", "go", "next"))
			.isInstanceOf(AssertionError.class)
			.hasMessageContaining("DENIED");
	}

	@Test
	void aDeferredEventIsNotProcessed() {
		StateMachine<String, String> machine = answering(() -> Flux.just(
				failed(answering(Flux::empty), ResultType.DEFERRED, new StateMachineException("planted"))));
		assertThatThrownBy(() -> doSendEventAndAssertFailed(machine, "go", ERROR)).isInstanceOf(AssertionError.class);
		StateMachine<String, String> completing = answering(
				() -> Flux.just(result(answering(Flux::empty), ResultType.DEFERRED)));
		assertThatThrownBy(() -> doSendEventAndAssertProcessed(completing, "go")).isInstanceOf(AssertionError.class)
			.hasMessageContaining("DEFERRED");
	}

	@Test
	void streamHelpersSendOneStream() {
		List<List<String>> streams = new ArrayList<>();
		Region<String, String> region = answering(Flux::empty);
		StateMachine<String, String> machine = streamOnly(events -> events.collectList().flatMapMany(messages -> {
			streams.add(messages.stream().map(Message::getPayload).toList());
			return Flux.just(result(region, ResultType.ACCEPTED));
		}));
		doSendEventsAndConsumeAll(machine, "go", "next");
		doSendEventsAndConsumeAllWithComplete(machine, "go", "next");
		assertThat(streams).containsExactly(List.of("go", "next"), List.of("go", "next"));
	}

	private static List<BiConsumer<StateMachine<String, String>, String[]>> severalEvents() {
		return List.of((m, events) -> doSendEventsAndAssertProcessed(m, events),
				(m, events) -> doSendEventsAndAssertResults(m, accepts(m), events));
	}

	@Test
	void regionalResultsMatchByIdentityTypeAndNumber() {
		Region<String, String> one = answering(Flux::empty);
		Region<String, String> two = answering(Flux::empty);
		StateMachine<String, String> machine = answering(() -> Flux.just(result(one, ResultType.ACCEPTED),
				result(two, ResultType.DENIED)));

		assertThatCode(() -> sendWithResults(machine, Map.of(one, ResultType.ACCEPTED, two, ResultType.DENIED)))
			.doesNotThrowAnyException();
		assertRejected(machine, Map.of(two, ResultType.ACCEPTED, one, ResultType.DENIED));
		assertRejected(machine, Map.of(one, ResultType.ACCEPTED));
		assertRejected(machine, Map.of(one, ResultType.ACCEPTED, answering(Flux::empty), ResultType.DENIED));
		assertRejected(machine, Map.of());

		StateMachine<String, String> repeating = answering(() -> Flux.just(result(one, ResultType.ACCEPTED),
				result(one, ResultType.ACCEPTED)));
		assertRejected(repeating, Map.of(one, ResultType.ACCEPTED));

		StateMachine<String, String> incomplete = answering(() -> Flux.just(result(one, ResultType.ACCEPTED)));
		assertRejected(incomplete, Map.of(one, ResultType.ACCEPTED, two, ResultType.DENIED));
	}

	@Test
	void equalButDifferentRegionsDoNotMatch() {
		Region<String, String> one = equalRegion();
		Region<String, String> two = equalRegion();
		assertThat(one).isEqualTo(two).isNotSameAs(two);
		StateMachine<String, String> machine = answering(() -> Flux.just(result(one, ResultType.ACCEPTED)));

		sendWithResults(machine, Map.of(one, ResultType.ACCEPTED));
		assertRejected(machine, Map.of(two, ResultType.ACCEPTED));
	}

	@Test
	void aDenialAllowsNoOtherResult() {
		Region<String, String> one = answering(Flux::empty);
		StateMachine<String, String> machine = answering(() -> Flux.just(result(one, ResultType.DENIED),
				result(answering(Flux::empty), ResultType.DENIED)));
		for (Helper helper : denied().toList()) {
			assertThatThrownBy(() -> helper.call().accept(machine)).isInstanceOf(AssertionError.class);
		}
	}

	private static void sendWithResults(StateMachine<String, String> machine,
			Map<Region<String, String>, ResultType> expected) {
		doSendEventAndAssertResults(machine, "go", expected);
		doSendEventAndAssertProcessed(machine, "go", expected);
	}

	private static void assertRejected(StateMachine<String, String> machine,
			Map<Region<String, String>, ResultType> expected) {
		assertThatThrownBy(() -> doSendEventAndAssertResults(machine, "go", expected))
			.isInstanceOf(AssertionError.class);
		assertThatThrownBy(() -> doSendEventAndAssertProcessed(machine, "go", expected))
			.isInstanceOf(AssertionError.class);
	}

	@Test
	void aFailureInALaterRegionIsNotHidden() {
		Region<String, String> one = answering(Flux::empty);
		Region<String, String> two = answering(Flux::empty);
		StateMachine<String, String> machine = answering(() -> Flux.just(result(one, ResultType.ACCEPTED),
				failed(two, ResultType.ACCEPTED, new StateMachineException("planted"))));

		assertThatThrownBy(() -> doSendEventAndAssertProcessed(machine, "go")).isInstanceOf(AssertionError.class)
			.hasStackTraceContaining("planted");
		assertThat(doSendEventAndAssertFailed(machine, "go", ERROR)).hasMessageContaining("planted");
	}

	@Test
	void everyFailureMustBeTheExpectedOne() {
		Region<String, String> one = answering(Flux::empty);
		Region<String, String> two = answering(Flux::empty);
		StateMachineEventResult<String, String> expected = failed(one, ResultType.ACCEPTED,
				new StateMachineException("planted"));

		StateMachine<String, String> otherType = answering(() -> Flux.just(expected,
				failed(two, ResultType.ACCEPTED, new IllegalStateException("other"))));
		assertThatThrownBy(() -> doSendEventAndAssertFailed(otherType, "go", ERROR)).isInstanceOf(AssertionError.class);

		StateMachine<String, String> otherRegion = answering(() -> Flux.just(result(two, ResultType.ACCEPTED),
				failed(one, ResultType.DENIED, new StateMachineException("planted"))));
		assertThatThrownBy(() -> doSendEventAndAssertFailed(otherRegion, "go", ERROR))
			.isInstanceOf(AssertionError.class);

		StateMachine<String, String> extra = answering(() -> Flux.just(expected, result(two, ResultType.DENIED)));
		doSendEventAndAssertFailed(extra, "go", ERROR, Map.of(one, ResultType.ACCEPTED, two, ResultType.DENIED));
		assertThatThrownBy(() -> doSendEventAndAssertFailed(extra, "go", ERROR, Map.of(one, ResultType.ACCEPTED)))
			.isInstanceOf(AssertionError.class);
	}

	@Test
	void receiptAndResultHelpersDoNotObserveCompletion() throws Exception {
		for (Helper helper : Stream.concat(receipt().limit(2), accepted().limit(2)).toList()) {
			StateMachine<String, String> machine = machine(failure());
			helper.call().accept(machine);
			assertThat(machine.getState().getId()).isEqualTo("S1");
		}
	}

	@Test
	@Timeout(60)
	void everyOverloadIsBounded() throws Exception {
		List<Helper> helpers = Stream
			.concat(all(), Stream.of(new Helper("complete events", m -> doSendEventsAndConsumeAllWithComplete(m, "go"))))
			.toList();
		ExecutorService executor = Executors.newCachedThreadPool();
		CountDownLatch busy = new CountDownLatch(1);
		try {
			// A limit must not depend on a free thread in the common pool.
			for (int i = 0; i < 2 * Runtime.getRuntime().availableProcessors(); i++) {
				ForkJoinPool.commonPool().execute(() -> awaitUninterrupted(busy));
			}
			List<CompletableFuture<Void>> calls = new ArrayList<>();
			for (Helper helper : helpers) {
				// They never answer, block the calling thread, consume the interrupt and never answer, or
				// turn the interrupt into an assertion error.
				StateMachine<String, String> silent = answering(Flux::never);
				StateMachine<String, String> blocking = machine(c -> awaitForever());
				StateMachine<String, String> stubborn = answering(() -> {
					assertThatThrownBy(TestUtilsEventHelperTests::awaitForever);
					return Flux.never();
				});
				StateMachine<String, String> asserting = answering(() -> {
					assertThatCode(TestUtilsEventHelperTests::awaitForever).doesNotThrowAnyException();
					return Flux.never();
				});
				for (StateMachine<String, String> machine : List.of(silent, blocking, stubborn, asserting)) {
					calls.add(CompletableFuture.runAsync(() -> {
						assertThatThrownBy(() -> helper.call().accept(machine)).as(helper.name())
							.isInstanceOf(AssertionError.class)
							.hasMessageMatching("(Results did not arrive|Processing did not complete) within PT.*");
						assertThat(Thread.currentThread().isInterrupted()).as(helper.name()).isFalse();
					}, executor));
				}
			}
			CompletableFuture.allOf(calls.toArray(CompletableFuture[]::new)).get();
		}
		finally {
			busy.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	void aHandledEventDoesNotInterruptTheCallerLater() throws Exception {
		doSendEventAndConsumeAll(machine(c -> {}), "go");
		Thread.sleep(Duration.ofSeconds(6).toMillis());
	}

	private static void awaitForever() {
		try {
			new CountDownLatch(1).await();
		}
		catch (InterruptedException e) {
			throw new IllegalStateException(e);
		}
	}

	private static void awaitUninterrupted(CountDownLatch latch) {
		try {
			latch.await();
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private static Action<String, String> failureOn(String event) {
		return context -> {
			if (event.equals(context.getEvent())) {
				throw new IllegalStateException("planted");
			}
		};
	}

	private static Action<String, String> failure() {
		return context -> {
			throw new IllegalStateException("planted");
		};
	}

	private static Message<String> message(String event) {
		return MessageBuilder.withPayload(event).build();
	}

	private static Map<Region<String, String>, ResultType> accepts(StateMachine<String, String> machine) {
		return Map.of(machine, ResultType.ACCEPTED);
	}

	private static StateMachineEventResult<String, String> result(Region<String, String> region, ResultType type) {
		return StateMachineEventResult.from(region, message("go"), type);
	}

	private static StateMachineEventResult<String, String> failed(Region<String, String> region, ResultType type,
			Throwable error) {
		return StateMachineEventResult.from(region, message("go"), type, Mono.error(error));
	}

	/** A started machine: "go" moves S0 to S1, and "next" moves S1 to S2. Both entries run the action. */
	private static StateMachine<String, String> machine(Action<String, String> entry) throws Exception {
		StateMachineBuilder.Builder<String, String> builder = StateMachineBuilder.builder();
		builder.configureStates().withStates().initial("S0").stateEntry("S1", entry).stateEntry("S2", entry);
		builder.configureTransitions()
			.withExternal().source("S0").target("S1").event("go").and()
			.withExternal().source("S1").target("S2").event("next");
		StateMachine<String, String> machine = builder.build();
		doStartAndAssert(machine);
		return machine;
	}

	/** A started machine in S2, which denies every event. */
	private static StateMachine<String, String> machineInS2() throws Exception {
		StateMachine<String, String> machine = machine(c -> {});
		doSendEventsAndAssertProcessed(machine, "go", "next");
		return machine;
	}

	/** A double that supports only a stream of events. */
	@SuppressWarnings("unchecked")
	private static StateMachine<String, String> streamOnly(
			Function<Flux<Message<String>>, Flux<StateMachineEventResult<String, String>>> dispatch) {
		return (StateMachine<String, String>) Proxy.newProxyInstance(StateMachine.class.getClassLoader(),
				new Class<?>[] { StateMachine.class }, (proxy, method, args) -> {
					if (method.getName().equals("sendEvents")) {
						return dispatch.apply((Flux<Message<String>>) args[0]);
					}
					throw new UnsupportedOperationException(method.getName());
				});
	}

	/** A region that equals every other region made here. */
	@SuppressWarnings("unchecked")
	private static Region<String, String> equalRegion() {
		return (Region<String, String>) Proxy.newProxyInstance(Region.class.getClassLoader(),
				new Class<?>[] { Region.class }, (proxy, method, args) -> switch (method.getName()) {
					case "getId", "toString" -> "equal";
					case "hashCode" -> 1;
					case "equals" -> args[0] instanceof Region<?, ?> other && "equal".equals(other.getId());
					default -> throw new UnsupportedOperationException(method.getName());
				});
	}

	/** A double that answers every event with the given results. A real machine always returns one. */
	@SuppressWarnings("unchecked")
	private static StateMachine<String, String> answering(
			Supplier<Flux<StateMachineEventResult<String, String>>> results) {
		return (StateMachine<String, String>) Proxy.newProxyInstance(StateMachine.class.getClassLoader(),
				new Class<?>[] { StateMachine.class }, (proxy, method, args) -> switch (method.getName()) {
					case "sendEvent", "sendEvents" -> results.get();
					case "getId", "toString" -> "double-" + System.identityHashCode(proxy);
					case "hashCode" -> System.identityHashCode(proxy);
					case "equals" -> proxy == args[0];
					default -> throw new UnsupportedOperationException(method.getName());
				});
	}
}
