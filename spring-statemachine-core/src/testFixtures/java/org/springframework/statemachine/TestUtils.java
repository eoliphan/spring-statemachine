/*
 * Copyright 2015-2021 the original author or authors.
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
import static org.springframework.statemachine.StateMachineSystemConstants.DEFAULT_ID_STATEMACHINE;
import static org.springframework.statemachine.StateMachineSystemConstants.DEFAULT_ID_STATEMACHINEFACTORY;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.springframework.beans.factory.BeanFactory;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.StateMachineEventResult.ResultType;
import org.springframework.statemachine.action.Action;
import org.springframework.statemachine.config.StateMachineFactory;
import org.springframework.statemachine.persist.StateMachinePersister;
import org.springframework.statemachine.region.Region;
import org.springframework.util.ReflectionUtils;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Utils for tests.
 *
 * @author Janne Valkealahti
 *
 */
public class TestUtils {

	private static final Duration RECEIPT_LIMIT = Duration.ofSeconds(5);

	private static final Duration PROCESSING_LIMIT = Duration.ofSeconds(10);

	/** Has its own thread, so that busy shared pools cannot delay a time limit. */
	private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(work -> {
		Thread thread = new Thread(work, "test-event-watchdog");
		thread.setDaemon(true);
		return thread;
	});

	@SuppressWarnings("unchecked")
	public static <S, E> StateMachine<S, E> resolveMachine(BeanFactory beanFactory) {
		assertThat(beanFactory.containsBean(DEFAULT_ID_STATEMACHINE)).isTrue();
		return (StateMachine<S, E>) beanFactory.getBean(DEFAULT_ID_STATEMACHINE);
	}

	@SuppressWarnings("unchecked")
	public static <S, E> StateMachine<S, E> resolveMachine(String id, BeanFactory beanFactory) {
		return (StateMachine<S, E>) beanFactory.getBean(id, StateMachine.class);
	}

	@SuppressWarnings("unchecked")
	public static <S, E> StateMachineFactory<S, E> resolveFactory(BeanFactory beanFactory) {
		assertThat(beanFactory.containsBean(DEFAULT_ID_STATEMACHINEFACTORY)).isTrue();
		return (StateMachineFactory<S, E>) beanFactory.getBean(DEFAULT_ID_STATEMACHINEFACTORY);
	}

	@SuppressWarnings("unchecked")
	public static <S, E> StateMachineFactory<S, E> resolveFactory(String id, BeanFactory beanFactory) {
		return (StateMachineFactory<S, E>) beanFactory.getBean(id, StateMachineFactory.class);
	}

	@SuppressWarnings("unchecked")
	public static <S, E, T> StateMachinePersister<S, E, T> resolvePersister(BeanFactory beanFactory) {
		return (StateMachinePersister<S, E, T>) beanFactory.getBean(StateMachinePersister.class);
	}

	@SuppressWarnings("unchecked")
	public static <S, E> Action<S, E> resolveAction(String id, BeanFactory beanFactory) {
		return (Action<S, E>) beanFactory.getBean(id, Action.class);
	}

	public static <S, E> void doStartAndAssert(StateMachine<S, E> stateMachine) {
		StepVerifier.create(stateMachine.startReactively()).expectComplete().verify();
	}

	public static <S, E> void doStopAndAssert(StateMachine<S, E> stateMachine) {
		StepVerifier.create(stateMachine.stopReactively()).expectComplete().verify();
	}

	public static <T> Mono<Message<T>> eventAsMono(T event) {
		return Mono.just(MessageBuilder.withPayload(event).build());
	}

	public static <T> Mono<Message<T>> eventAsMono(Message<T> event) {
		return Mono.just(event);
	}

	@SafeVarargs
	public static <T> Flux<Message<T>> eventsAsFlux(T... events) {
		return Flux.fromArray(events).map(e -> MessageBuilder.withPayload(e).build());
	}

	/**
	 * Receipt only: requires at least one regional result and accepts any result type. Processing may
	 * still fail, use {@link #doSendEventAndAssertProcessed} when a test depends on its success.
	 */
	public static <S, E> void doSendEventAndConsumeAll(StateMachine<S, E> stateMachine, E event) {
		doSendEventAndConsumeAll(stateMachine, message(event));
	}

	/** Receipt only, see {@link #doSendEventAndConsumeAll(StateMachine, Object)}. */
	public static <S, E> void doSendEventAndConsumeAll(StateMachine<S, E> stateMachine, Message<E> event) {
		assertReceived(receive(() -> stateMachine.sendEvent(eventAsMono(event))));
	}

	/** Receipt only: requires exactly one result, and that it is a denial. */
	public static <S, E> void doSendEventAndConsumeResultAsDenied(StateMachine<S, E> stateMachine, E event) {
		doSendEventAndConsumeResultAsDenied(stateMachine, message(event));
	}

	/** Receipt only: requires exactly one result, and that it is a denial. */
	public static <S, E> void doSendEventAndConsumeResultAsDenied(StateMachine<S, E> stateMachine, Message<E> event) {
		assertThat(receive(() -> stateMachine.sendEvent(eventAsMono(event))))
			.extracting(StateMachineEventResult::getResultType)
			.containsExactly(ResultType.DENIED);
	}

	/** Receipt only: sends the events as one stream and requires at least one result in total. */
	@SafeVarargs
	public static <S, E> void doSendEventsAndConsumeAll(StateMachine<S, E> stateMachine, E... events) {
		assertReceived(receive(() -> stateMachine.sendEvents(eventsAsFlux(events))));
	}

	/**
	 * Sends the events as one stream, without waiting for one event before the next. Requires at least
	 * one result in total and every completion to succeed, but a denied event passes. Use
	 * {@link #doSendEventsAndAssertProcessed} unless the test depends on the stream.
	 */
	@SafeVarargs
	public static <S, E> void doSendEventsAndConsumeAllWithComplete(StateMachine<S, E> stateMachine, E... events) {
		assertReceived(within(PROCESSING_LIMIT, "Processing did not complete",
				() -> stateMachine.sendEvents(eventsAsFlux(events))
					.flatMap(result -> result.complete().thenReturn(result))
					.collectList()));
	}

	/**
	 * Requires exactly the expected result from each region, in any order. Regions match by identity.
	 * Does not observe processing completion.
	 */
	public static <S, E> void doSendEventAndAssertResults(StateMachine<S, E> stateMachine, E event,
			Map<? extends Region<S, E>, ResultType> expected) {
		doSendEventAndAssertResults(stateMachine, message(event), expected);
	}

	/** See {@link #doSendEventAndAssertResults(StateMachine, Object, Map)}. */
	public static <S, E> void doSendEventAndAssertResults(StateMachine<S, E> stateMachine, Message<E> event,
			Map<? extends Region<S, E>, ResultType> expected) {
		assertResults(receive(() -> stateMachine.sendEvent(eventAsMono(event))), expected);
	}

	/** Sends the events one at a time and requires the same expected regional results for each. */
	@SafeVarargs
	public static <S, E> void doSendEventsAndAssertResults(StateMachine<S, E> stateMachine,
			Map<? extends Region<S, E>, ResultType> expected, E... events) {
		assertThat(events).as("events to send").isNotEmpty();
		for (E event : events) {
			doSendEventAndAssertResults(stateMachine, event, expected);
		}
	}

	/**
	 * Requires at least one region to accept the event, and every region to complete without an error.
	 * Other regions may deny it. Pass the expected results to require each region's response.
	 */
	public static <S, E> void doSendEventAndAssertProcessed(StateMachine<S, E> stateMachine, E event) {
		doSendEventAndAssertProcessed(stateMachine, message(event));
	}

	/** See {@link #doSendEventAndAssertProcessed(StateMachine, Object)}. */
	public static <S, E> void doSendEventAndAssertProcessed(StateMachine<S, E> stateMachine, Message<E> event) {
		assertProcessed(process(stateMachine, event));
	}

	/** Requires successful processing and exactly the expected result from each region. */
	public static <S, E> void doSendEventAndAssertProcessed(StateMachine<S, E> stateMachine, E event,
			Map<? extends Region<S, E>, ResultType> expected) {
		doSendEventAndAssertProcessed(stateMachine, message(event), expected);
	}

	/** Requires successful processing and exactly the expected result from each region. */
	public static <S, E> void doSendEventAndAssertProcessed(StateMachine<S, E> stateMachine, Message<E> event,
			Map<? extends Region<S, E>, ResultType> expected) {
		List<Processed<S, E>> processed = process(stateMachine, event);
		assertResults(processed.stream().map(Processed::result).toList(), expected);
		assertProcessed(processed);
	}

	/** Sends the events one at a time and requires successful processing of each. */
	@SafeVarargs
	public static <S, E> void doSendEventsAndAssertProcessed(StateMachine<S, E> stateMachine, E... events) {
		assertThat(events).as("events to send").isNotEmpty();
		for (E event : events) {
			doSendEventAndAssertProcessed(stateMachine, event);
		}
	}

	/**
	 * Requires a region to accept the event and its processing to fail. Every completion error must
	 * come from an accepting region and have the given type. Pass the expected results to require each
	 * region's response.
	 *
	 * @return the first completion error
	 */
	public static <S, E, T extends Throwable> T doSendEventAndAssertFailed(StateMachine<S, E> stateMachine, E event,
			Class<T> errorType) {
		return doSendEventAndAssertFailed(stateMachine, message(event), errorType);
	}

	/** See {@link #doSendEventAndAssertFailed(StateMachine, Object, Class)}. */
	public static <S, E, T extends Throwable> T doSendEventAndAssertFailed(StateMachine<S, E> stateMachine,
			Message<E> event, Class<T> errorType) {
		return assertFailed(process(stateMachine, event), errorType);
	}

	/** Requires failed processing and exactly the expected result from each region. */
	public static <S, E, T extends Throwable> T doSendEventAndAssertFailed(StateMachine<S, E> stateMachine, E event,
			Class<T> errorType, Map<? extends Region<S, E>, ResultType> expected) {
		return doSendEventAndAssertFailed(stateMachine, message(event), errorType, expected);
	}

	/** Requires failed processing and exactly the expected result from each region. */
	public static <S, E, T extends Throwable> T doSendEventAndAssertFailed(StateMachine<S, E> stateMachine,
			Message<E> event, Class<T> errorType, Map<? extends Region<S, E>, ResultType> expected) {
		List<Processed<S, E>> processed = process(stateMachine, event);
		assertResults(processed.stream().map(Processed::result).toList(), expected);
		return assertFailed(processed, errorType);
	}

	/**
	 * Sends the events one at a time. Requires successful processing of each event before the last, and
	 * the processing of the last event to fail.
	 *
	 * @return the first completion error of the last event
	 */
	@SafeVarargs
	public static <S, E, T extends Throwable> T doSendEventsAndAssertFailed(StateMachine<S, E> stateMachine,
			Class<T> errorType, E... events) {
		assertThat(events).as("events to send").isNotEmpty();
		int last = events.length - 1;
		for (int i = 0; i < last; i++) {
			doSendEventAndAssertProcessed(stateMachine, events[i]);
		}
		return doSendEventAndAssertFailed(stateMachine, events[last], errorType);
	}

	private record Processed<S, E>(StateMachineEventResult<S, E> result, Throwable error) {
	}

	/** Equal only for the same region object, even when a region defines its own equality. */
	private record RegionResult(Region<?, ?> region, ResultType type) {

		@Override
		public boolean equals(Object other) {
			return other instanceof RegionResult that && region == that.region && type == that.type;
		}

		@Override
		public int hashCode() {
			return 31 * System.identityHashCode(region) + type.hashCode();
		}
	}

	private static <E> Message<E> message(E event) {
		return MessageBuilder.withPayload(event).build();
	}

	private static <S, E> List<StateMachineEventResult<S, E>> receive(
			Supplier<Flux<StateMachineEventResult<S, E>>> results) {
		return within(RECEIPT_LIMIT, "Results did not arrive", () -> results.get().collectList());
	}

	private static <S, E> List<Processed<S, E>> process(StateMachine<S, E> stateMachine, Message<E> event) {
		return within(PROCESSING_LIMIT, "Processing did not complete", () -> stateMachine.sendEvent(eventAsMono(event))
			.flatMap(result -> result.complete()
				.then(Mono.just(new Processed<>(result, null)))
				.onErrorResume(e -> Mono.just(new Processed<>(result, e))))
			.collectList());
	}

	private static <S, E> void assertReceived(List<StateMachineEventResult<S, E>> results) {
		assertThat(results).as("regional results").isNotEmpty();
	}

	private static <S, E> void assertResults(List<StateMachineEventResult<S, E>> results,
			Map<? extends Region<S, E>, ResultType> expected) {
		assertThat(expected).as("expected regional results").isNotEmpty();
		List<RegionResult> actual = results.stream()
			.map(result -> new RegionResult(result.getRegion(), result.getResultType()))
			.toList();
		List<RegionResult> wanted = new ArrayList<>();
		expected.forEach((region, type) -> wanted.add(new RegionResult(region, type)));
		assertThat(actual).as("regional results").containsExactlyInAnyOrderElementsOf(wanted);
	}

	private static <S, E> void assertAccepted(List<Processed<S, E>> processed) {
		assertThat(processed).as("regional results")
			.extracting(p -> p.result().getResultType())
			.contains(ResultType.ACCEPTED);
	}

	private static <S, E> void assertProcessed(List<Processed<S, E>> processed) {
		assertAccepted(processed);
		for (Processed<S, E> p : processed) {
			if (p.error() != null) {
				throw new AssertionError("Processing failed in region " + p.result().getRegion().getId(), p.error());
			}
		}
	}

	private static <S, E, T extends Throwable> T assertFailed(List<Processed<S, E>> processed, Class<T> errorType) {
		assertAccepted(processed);
		List<Processed<S, E>> failed = processed.stream().filter(p -> p.error() != null).toList();
		assertThat(failed).as("completion errors").isNotEmpty().allSatisfy(p -> {
			assertThat(p.error()).isInstanceOf(errorType);
			assertThat(p.result().getResultType()).as("result of the failed region").isEqualTo(ResultType.ACCEPTED);
		});
		return errorType.cast(failed.get(0).error());
	}

	/**
	 * Subscribes and waits on the calling thread, because some machines depend on its thread locals.
	 * From the limit on, the thread is interrupted until the call ends. This also bounds actions that
	 * block this thread, one after another or after consuming an interrupt. Work that never returns and
	 * ignores interruption is not bounded.
	 */
	private static <T> T within(Duration limit, String problem, Supplier<Mono<T>> work) {
		Thread caller = Thread.currentThread();
		Object lock = new Object();
		boolean[] done = new boolean[1];
		boolean[] expired = new boolean[1];
		ScheduledFuture<?> watchdog = WATCHDOG.scheduleAtFixedRate(() -> {
			synchronized (lock) {
				if (!done[0]) {
					expired[0] = true;
					caller.interrupt();
				}
			}
		}, limit.toMillis(), 100, TimeUnit.MILLISECONDS);
		T value = null;
		RuntimeException failure = null;
		try {
			value = work.get().block();
		}
		catch (RuntimeException e) {
			failure = e;
		}
		finally {
			watchdog.cancel(false);
			synchronized (lock) {
				done[0] = true;
				if (expired[0]) {
					Thread.interrupted();
				}
			}
		}
		if (expired[0]) {
			throw new AssertionError(problem + " within " + limit, failure);
		}
		if (failure != null) {
			throw new AssertionError("Event stream failed", failure);
		}
		return value;
	}

	@SuppressWarnings("unchecked")
	public static <T> T readField(String name, Object target) throws Exception {
		Field field = null;
		Class<?> clazz = target.getClass();
		do {
			try {
				field = clazz.getDeclaredField(name);
			} catch (Exception ex) {
			}

			clazz = clazz.getSuperclass();
		} while (field == null && !clazz.equals(Object.class));

		if (field == null)
			throw new IllegalArgumentException("Cannot find field '" + name + "' in the class hierarchy of "
					+ target.getClass());
		field.setAccessible(true);
		return (T) field.get(target);
	}

	@SuppressWarnings("unchecked")
	public static <T> T callMethod(String name, Object target) throws Exception {
		Class<?> clazz = target.getClass();
		Method method = ReflectionUtils.findMethod(clazz, name);

		if (method == null)
			throw new IllegalArgumentException("Cannot find method '" + method + "' in the class hierarchy of "
					+ target.getClass());
		method.setAccessible(true);
		return (T) ReflectionUtils.invokeMethod(method, target);
	}

	public static void setField(String name, Object target, Object value) throws Exception {
		Field field = null;
		Class<?> clazz = target.getClass();
		do {
			try {
				field = clazz.getDeclaredField(name);
			} catch (Exception ex) {
			}

			clazz = clazz.getSuperclass();
		} while (field == null && !clazz.equals(Object.class));

		if (field == null)
			throw new IllegalArgumentException("Cannot find field '" + name + "' in the class hierarchy of "
					+ target.getClass());
		field.setAccessible(true);
		field.set(target, value);
	}

	@SuppressWarnings("unchecked")
	public static <T> T callMethod(String name, Object target, Object[] args, Class<?>[] argsTypes) throws Exception {
		Class<?> clazz = target.getClass();
		Method method = ReflectionUtils.findMethod(clazz, name, argsTypes);

		if (method == null)
			throw new IllegalArgumentException("Cannot find method '" + method + "' in the class hierarchy of "
					+ target.getClass());
		method.setAccessible(true);
		return (T) ReflectionUtils.invokeMethod(method, target, args);
	}

}
