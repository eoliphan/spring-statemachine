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
import static org.springframework.statemachine.TestUtils.doSendEventAndConsumeAll;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.context.Lifecycle;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.guard.Guard;
import org.springframework.statemachine.listener.StateMachineListenerAdapter;
import org.springframework.statemachine.persist.DefaultStateMachinePersister;
import org.springframework.statemachine.state.DefaultPseudoState;
import org.springframework.statemachine.state.ObjectState;
import org.springframework.statemachine.state.PseudoStateKind;
import org.springframework.statemachine.state.State;
import org.springframework.statemachine.support.DefaultStateMachineContext;
import org.springframework.statemachine.transition.Transition;

import reactor.test.StepVerifier;

@Timeout(10)
class StateMachineResetTriggerlessTests {

	private static final Duration TIMEOUT = Duration.ofSeconds(5);

	private static final int MAX_ACTIONS = 8;

	@Test
	void resetReactivelyToTriggerlessChainEndingInEndStateRunsActionOnce() throws Exception {
		AtomicInteger actionCount = new AtomicInteger();
		StateMachine<String, String> machine = buildMachine(true, false,
				context -> actionCount.get() < MAX_ACTIONS, actionCount);
		RecordingListener listener = new RecordingListener();
		machine.addStateListener(listener);

		try {
			reset(machine, contextOf("s2"));
			start(machine);

			assertThat(actionCount.get()).isEqualTo(1);
			assertThat(machine.getState().getId()).isEqualTo("s4");
			assertThat(machine.isComplete()).isTrue();
			assertThat(isRunning(machine)).isFalse();

			assertThat(listener.startedStates).containsExactly("s4");
			assertThat(listener.stoppedStates).containsExactly("s4");
			assertThat(count(listener.enteredStates, "s3")).isEqualTo(1);
			assertThat(count(listener.enteredStates, "s4")).isEqualTo(1);
			assertThat(count(listener.changedToStates, "s4")).isEqualTo(1);
			assertThat(count(listener.endedTransitions, "s2->s3")).isEqualTo(1);
			assertThat(count(listener.endedTransitions, "s3->s4")).isEqualTo(1);
			assertThat(listener.errors).isEmpty();
		} finally {
			stop(machine);
		}
	}

	@Test
	void resetSynchronouslyToTriggerlessChainEndingInEndStateRunsActionOnce() throws Exception {
		AtomicInteger actionCount = new AtomicInteger();
		StateMachine<String, String> machine = buildMachine(true, false,
				context -> actionCount.get() < MAX_ACTIONS, actionCount);
		RecordingListener listener = new RecordingListener();
		machine.addStateListener(listener);

		try {
			resetSync(machine, contextOf("s2"));
			startSync(machine);

			assertThat(actionCount.get()).isEqualTo(1);
			assertThat(machine.getState().getId()).isEqualTo("s4");
			assertThat(machine.isComplete()).isTrue();
			assertThat(isRunning(machine)).isFalse();

			assertThat(listener.startedStates).containsExactly("s4");
			assertThat(listener.stoppedStates).containsExactly("s4");
			assertThat(count(listener.enteredStates, "s4")).isEqualTo(1);
			assertThat(listener.errors).isEmpty();
		} finally {
			stop(machine);
		}
	}

	@Test
	void resetToTriggerlessChainEndingInNormalStateRunsOnceAndSupportsStopRestart() throws Exception {
		AtomicInteger actionCount = new AtomicInteger();
		StateMachine<String, String> machine = buildMachine(false, false,
				context -> actionCount.get() < MAX_ACTIONS, actionCount);
		RecordingListener listener = new RecordingListener();
		machine.addStateListener(listener);

		try {
			reset(machine, contextOf("s2"));
			start(machine);

			assertThat(actionCount.get()).isEqualTo(1);
			assertThat(machine.getState().getId()).isEqualTo("s4");
			assertThat(isRunning(machine)).isTrue();
			assertThat(machine.isComplete()).isFalse();

			stop(machine);

			assertThat(machine.getState().getId()).isEqualTo("s4");
			assertThat(isRunning(machine)).isFalse();
			assertThat(listener.stoppedStates).containsExactly("s4");

			start(machine);

			assertThat(machine.getState().getId()).isEqualTo("s1");
			assertThat(isRunning(machine)).isTrue();
			assertThat(machine.isComplete()).isFalse();
			assertThat(actionCount.get()).isEqualTo(1);
			assertThat(listener.errors).isEmpty();
		} finally {
			stop(machine);
		}
	}

	@Test
	void normalStartupStopRestartAndCompletionPreserveLifecycleAndActionCount() throws Exception {
		AtomicInteger actionCount = new AtomicInteger();
		StateMachine<String, String> machine = buildMachine(true, false,
				context -> actionCount.get() < MAX_ACTIONS, actionCount);
		RecordingListener listener = new RecordingListener();
		machine.addStateListener(listener);

		try {
			start(machine);
			assertThat(machine.getState().getId()).isEqualTo("s1");
			assertThat(isRunning(machine)).isTrue();
			assertThat(listener.startedStates).hasSize(1);

			stop(machine);
			assertThat(machine.getState().getId()).isEqualTo("s1");
			assertThat(isRunning(machine)).isFalse();
			assertThat(listener.stoppedStates).hasSize(1);

			start(machine);
			assertThat(machine.getState().getId()).isEqualTo("s1");
			assertThat(isRunning(machine)).isTrue();
			assertThat(listener.startedStates).hasSize(2);

			doSendEventAndConsumeAll(machine, "e1");
			assertThat(actionCount.get()).isEqualTo(1);
			assertThat(machine.getState().getId()).isEqualTo("s4");
			assertThat(machine.isComplete()).isTrue();
			assertThat(isRunning(machine)).isFalse();
			assertThat(count(listener.enteredStates, "s4")).isEqualTo(1);
			assertThat(listener.stoppedStates).containsExactly("s1", "s4");
			assertThat(listener.errors).isEmpty();
		} finally {
			stop(machine);
		}
	}

	@Test
	void restartWithoutResetAfterStoppingAtS2TraversesTriggerlessChainOnce() throws Exception {
		AtomicInteger actionCount = new AtomicInteger();
		AtomicBoolean guardEnabled = new AtomicBoolean(false);
		StateMachine<String, String> machine = buildMachine(true, true,
				context -> guardEnabled.get() && actionCount.get() < MAX_ACTIONS, actionCount);
		RecordingListener listener = new RecordingListener();
		machine.addStateListener(listener);

		try {
			start(machine);
			assertThat(machine.getState().getId()).isEqualTo("s2");
			assertThat(isRunning(machine)).isTrue();
			assertThat(actionCount.get()).isZero();

			stop(machine);
			assertThat(machine.getState().getId()).isEqualTo("s2");
			assertThat(isRunning(machine)).isFalse();
			assertThat(listener.stoppedStates).containsExactly("s2");

			guardEnabled.set(true);
			start(machine);

			assertThat(actionCount.get()).isEqualTo(1);
			assertThat(machine.getState().getId()).isEqualTo("s4");
			assertThat(machine.isComplete()).isTrue();
			assertThat(isRunning(machine)).isFalse();
			assertThat(count(listener.enteredStates, "s4")).isEqualTo(1);
			assertThat(listener.stoppedStates).containsExactly("s2", "s4");
			assertThat(listener.errors).isEmpty();
		} finally {
			stop(machine);
		}
	}

	@Test
	void resetToNullAfterStoppingAtS2StartsAtInitialState() throws Exception {
		AtomicInteger actionCount = new AtomicInteger();
		AtomicBoolean guardEnabled = new AtomicBoolean(false);
		StateMachine<String, String> machine = buildMachine(true, false,
				context -> guardEnabled.get() && actionCount.get() < MAX_ACTIONS, actionCount);

		try {
			start(machine);
			doSendEventAndConsumeAll(machine, "e1");
			assertThat(machine.getState().getId()).isEqualTo("s2");

			stop(machine);
			assertThat(machine.getState().getId()).isEqualTo("s2");

			reset(machine, null);
			start(machine);

			assertThat(machine.getState().getId()).isEqualTo("s1");
			assertThat(isRunning(machine)).isTrue();
			assertThat(machine.isComplete()).isFalse();
			assertThat(actionCount.get()).isZero();
		} finally {
			stop(machine);
		}
	}

	@Test
	void resetDirectlyToEndStateAndStartCompletesWithoutRunningActions() throws Exception {
		AtomicInteger actionCount = new AtomicInteger();
		StateMachine<String, String> machine = buildMachine(true, false,
				context -> actionCount.get() < MAX_ACTIONS, actionCount);
		RecordingListener listener = new RecordingListener();
		machine.addStateListener(listener);

		try {
			reset(machine, contextOf("s4"));
			assertThat(machine.getState().getId()).isEqualTo("s4");
			assertThat(machine.isComplete()).isTrue();

			start(machine);

			assertThat(machine.getState().getId()).isEqualTo("s4");
			assertThat(machine.isComplete()).isTrue();
			assertThat(isRunning(machine)).isFalse();
			assertThat(listener.startedStates).containsExactly("s4");
			assertThat(listener.stoppedStates).containsExactly("s4");
			assertThat(actionCount.get()).isZero();
			assertThat(listener.errors).isEmpty();
		} finally {
			stop(machine);
		}
	}

	@Test
	void resetSubmachineToTriggerlessChainEndingInEndStateRunsActionOnce() throws Exception {
		AtomicInteger actionCount = new AtomicInteger();
		StateMachine<String, String> submachine = buildMachine(true, false,
				context -> actionCount.get() < MAX_ACTIONS, actionCount);
		RecordingListener subListener = new RecordingListener();
		submachine.addStateListener(subListener);

		var parentBuilder = StateMachineBuilder.<String, String>builder();
		parentBuilder.configureStates().withStates()
				.initial("p1")
				.state("p2", submachine);
		parentBuilder.configureTransitions()
				.withExternal().source("p1").target("p2").event("enter");
		StateMachine<String, String> parent = parentBuilder.build();

		StateMachineContext<String, String> parentContext = new DefaultStateMachineContext<String, String>(
				List.of(contextOf("s2")), "p2", null, null, null);

		try {
			reset(parent, parentContext);
			start(parent);

			assertThat(actionCount.get()).isEqualTo(1);
			assertThat(submachine.getState().getId()).isEqualTo("s4");
			assertThat(submachine.isComplete()).isTrue();
			assertThat(isRunning(submachine)).isFalse();
			assertThat(parent.getState().getIds()).containsExactlyInAnyOrder("p2", "s4");
			assertThat(isRunning(parent)).isTrue();
			assertThat(parent.isComplete()).isFalse();

			assertThat(subListener.startedStates).hasSize(1);
			assertThat(subListener.stoppedStates).containsExactly("s4");
			assertThat(count(subListener.enteredStates, "s4")).isEqualTo(1);
			assertThat(count(subListener.changedToStates, "s4")).isEqualTo(1);
			assertThat(subListener.errors).isEmpty();
		} finally {
			try {
				stop(parent);
			} finally {
				stop(submachine);
			}
		}
	}

	@Test
	void ordinaryRestartInitialActionSeesStoppedStateAndPersists() throws Exception {
		AtomicInteger startCount = new AtomicInteger();
		AtomicReference<String> restartObservedStateId = new AtomicReference<>();
		AtomicReference<Throwable> restartPersistError = new AtomicReference<>();
		AtomicReference<StateMachineContext<String, String>> persistedContext = new AtomicReference<>();
		DefaultStateMachinePersister<String, String, String> persister = new DefaultStateMachinePersister<>(
				new StateMachinePersist<String, String, String>() {

					@Override
					public void write(StateMachineContext<String, String> context, String contextObj) {
						persistedContext.set(context);
					}

					@Override
					public StateMachineContext<String, String> read(String contextObj) {
						return persistedContext.get();
					}

				});

		var builder = StateMachineBuilder.<String, String>builder();
		builder.configureStates().withStates()
				.initial("s1", context -> {
					if (startCount.incrementAndGet() == 2) {
						State<String, String> state = context.getStateMachine().getState();
						restartObservedStateId.set(state != null ? state.getId() : null);
						try {
							persister.persist(context.getStateMachine(), "machine");
						} catch (Throwable ex) {
							restartPersistError.set(ex);
						}
					}
				})
				.state("s2");
		builder.configureTransitions()
				.withExternal().source("s1").target("s2").event("e1");
		StateMachine<String, String> machine = builder.build();

		try {
			start(machine);
			assertThat(machine.getState().getId()).isEqualTo("s1");

			stop(machine);
			assertThat(machine.getState().getId()).isEqualTo("s1");

			start(machine);
			assertThat(startCount.get()).isEqualTo(2);
			assertThat(restartObservedStateId.get()).isEqualTo("s1");
			assertThat(restartPersistError.get()).isNull();
			assertThat(persistedContext.get()).isNotNull();
			assertThat(persistedContext.get().getState()).isEqualTo("s1");
			assertThat(machine.getState().getId()).isEqualTo("s1");
		} finally {
			stop(machine);
		}
	}

	@Test
	void getStateReReadsCurrentStateAfterInterleavedResetDuringIsComplete() {
		State<String, String> s1 = new ObjectState<>("s1", new DefaultPseudoState<>(PseudoStateKind.INITIAL));
		State<String, String> s2 = new ObjectState<>("s2");
		AtomicBoolean injectReset = new AtomicBoolean(false);
		ObjectStateMachine<String, String> machine = new ObjectStateMachine<String, String>(
				List.of(s1, s2), List.of(), s1) {

			@Override
			public boolean isComplete() {
				if (injectReset.compareAndSet(true, false)) {
					reset(this, contextOf("s2"));
				}
				return super.isComplete();
			}

		};
		machine.afterPropertiesSet();

		try {
			start(machine);
			stop(machine);
			assertThat(machine.getState().getId()).isEqualTo("s1");

			injectReset.set(true);
			State<String, String> interleaved = machine.getState();

			assertThat(injectReset.get()).isFalse();
			assertThat(interleaved).isNotNull();
			assertThat(interleaved.getId()).isEqualTo("s2");
			assertThat(machine.getState().getId()).isEqualTo("s2");
		} finally {
			stop(machine);
		}
	}

	private static StateMachine<String, String> buildMachine(boolean endState, boolean triggerlessFromInitial,
			Guard<String, String> guard, AtomicInteger actionCount) throws Exception {
		var builder = StateMachineBuilder.<String, String>builder();
		var states = builder.configureStates().withStates()
				.initial("s1")
				.state("s2")
				.state("s3");
		if (endState) {
			states.end("s4");
		} else {
			states.state("s4");
		}
		var first = builder.configureTransitions().withExternal().source("s1").target("s2");
		if (!triggerlessFromInitial) {
			first.event("e1");
		}
		first.and()
				.withExternal().source("s2").target("s3")
					.guard(guard)
					.action(context -> actionCount.incrementAndGet())
				.and()
				.withExternal().source("s3").target("s4");
		return builder.build();
	}

	private static StateMachineContext<String, String> contextOf(String state) {
		return new DefaultStateMachineContext<>(state, null, null, null);
	}

	private static boolean isRunning(StateMachine<?, ?> machine) {
		return ((Lifecycle) machine).isRunning();
	}

	private static void start(StateMachine<String, String> machine) {
		StepVerifier.create(machine.startReactively()).expectComplete().verify(TIMEOUT);
	}

	private static void stop(StateMachine<String, String> machine) {
		StepVerifier.create(machine.stopReactively()).expectComplete().verify(TIMEOUT);
	}

	private static void reset(StateMachine<String, String> machine, StateMachineContext<String, String> context) {
		machine.getStateMachineAccessor().doWithAllRegions(access ->
				StepVerifier.create(access.resetStateMachineReactively(context)).expectComplete().verify(TIMEOUT));
	}

	@SuppressWarnings("deprecation")
	private static void resetSync(StateMachine<String, String> machine, StateMachineContext<String, String> context) {
		machine.getStateMachineAccessor().doWithAllRegions(access -> access.resetStateMachine(context));
	}

	@SuppressWarnings("deprecation")
	private static void startSync(StateMachine<String, String> machine) {
		machine.start();
	}

	private static long count(List<String> values, String target) {
		return values.stream().filter(value -> Objects.equals(value, target)).count();
	}

	private static final class RecordingListener extends StateMachineListenerAdapter<String, String> {

		final List<String> startedStates = new CopyOnWriteArrayList<>();

		final List<String> stoppedStates = new CopyOnWriteArrayList<>();

		final List<String> enteredStates = new CopyOnWriteArrayList<>();

		final List<String> changedToStates = new CopyOnWriteArrayList<>();

		final List<String> endedTransitions = new CopyOnWriteArrayList<>();

		final List<Exception> errors = new CopyOnWriteArrayList<>();

		@Override
		public void stateMachineStarted(StateMachine<String, String> stateMachine) {
			State<String, String> state = stateMachine.getState();
			startedStates.add(state != null ? state.getId() : null);
		}

		@Override
		public void stateMachineStopped(StateMachine<String, String> stateMachine) {
			State<String, String> state = stateMachine.getState();
			stoppedStates.add(state != null ? state.getId() : null);
		}

		@Override
		public void stateEntered(State<String, String> state) {
			if (state != null) {
				enteredStates.add(state.getId());
			}
		}

		@Override
		public void stateChanged(State<String, String> from, State<String, String> to) {
			if (to != null) {
				changedToStates.add(to.getId());
			}
		}

		@Override
		public void transitionEnded(Transition<String, String> transition) {
			if (transition != null && transition.getSource() != null && transition.getTarget() != null) {
				endedTransitions.add(transition.getSource().getId() + "->" + transition.getTarget().getId());
			}
		}

		@Override
		public void stateMachineError(StateMachine<String, String> stateMachine, Exception exception) {
			errors.add(exception);
		}

	}

}
