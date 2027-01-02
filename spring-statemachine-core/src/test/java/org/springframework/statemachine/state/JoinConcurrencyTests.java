/*
 * Copyright 2027 the original author or authors.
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
package org.springframework.statemachine.state;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.action.Action;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.region.RegionExecutionPolicy;

import reactor.core.publisher.Mono;

/**
 * Source states of a join which complete at the same moment in parallel regions.
 * The failures depend on timing, so each test repeats its case many times.
 */
class JoinConcurrencyTests {

	// more parties than processors would wait for a thread of the parallel scheduler
	private static final int PARTIES = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors()));
	private static final int MACHINE_ROUNDS = 2_000;
	private static final int TRACKER_ROUNDS = 100_000;

	@Test
	void machinePassesTheJoinOnceWhenAllRegionsCompleteTogether() throws Exception {
		for (int round = 0; round < MACHINE_ROUNDS; round++) {
			AtomicInteger arrived = new AtomicInteger();
			AtomicInteger targetEntries = new AtomicInteger();
			StateMachine<String, String> machine = build(ctx -> arriveTogether(arrived, PARTIES),
					ctx -> targetEntries.incrementAndGet());
			machine.startReactively().block(Duration.ofSeconds(5));
			machine.sendEvent(Mono.just(MessageBuilder.withPayload("GO").build())).flatMap(r -> r.complete())
				.blockLast(Duration.ofSeconds(5));
			await().alias("round " + round).atMost(Duration.ofSeconds(5)).pollDelay(Duration.ZERO)
				.pollInterval(Duration.ofMillis(1))
				.untilAsserted(() -> assertThat(machine.getState().getIds()).containsExactly("DONE"));
			assertThat(targetEntries).as("round %s", round).hasValue(1);
			machine.stopReactively().block(Duration.ofSeconds(5));
		}
	}

	@Test
	void joinAnnouncesItsCompletionOnceWhenSourcesCompleteTogether() throws Exception {
		List<StateListener<String, String>> sources = new ArrayList<>();
		List<List<State<String, String>>> joins = new ArrayList<>();
		for (int i = 0; i < PARTIES; i++) {
			joins.add(List.of(new ObjectState<String, String>("S" + i) {
				@Override
				public void addStateListener(StateListener<String, String> listener) {
					sources.add(listener);
				}
			}));
		}
		JoinPseudoState<String, String> join = new JoinPseudoState<>(joins, List.of());
		AtomicInteger completions = new AtomicInteger();
		join.setPseudoStateListeners(List.of(ctx -> completions.incrementAndGet()));
		ExecutorService threads = Executors.newFixedThreadPool(PARTIES);
		try {
			for (int round = 0; round < TRACKER_ROUNDS; round++) {
				completions.set(0);
				AtomicInteger arrived = new AtomicInteger();
				List<Future<?>> results = new ArrayList<>();
				for (StateListener<String, String> source : sources) {
					results.add(threads.submit(() -> {
						arriveTogether(arrived, PARTIES);
						source.onComplete(null);
					}));
				}
				for (Future<?> result : results) {
					result.get(5, TimeUnit.SECONDS);
				}
				assertThat(completions).as("round %s", round).hasValue(1);
				join.exit(null).block();
			}
		} finally {
			threads.shutdownNow();
		}
	}

	private static void arriveTogether(AtomicInteger arrived, int parties) {
		arrived.incrementAndGet();
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
		while (arrived.get() < parties && System.nanoTime() < deadline) {
			Thread.onSpinWait();
		}
	}

	private static StateMachine<String, String> build(Action<String, String> sourceEntry, Action<String, String> targetEntry)
			throws Exception {
		List<String> regions = IntStream.range(0, PARTIES).mapToObj(i -> "R" + i).toList();
		var builder = StateMachineBuilder.<String, String>builder();
		builder.configureConfiguration().withConfiguration().regionExecutionPolicy(RegionExecutionPolicy.PARALLEL);
		var states = builder.configureStates().withStates().initial("READY").fork("FORK").state("PARALLEL").join("JOIN")
			.stateEntry("DONE", targetEntry);
		var transitions = builder.configureTransitions();
		transitions.withExternal().source("READY").target("FORK").event("GO").and()
			.withFork().source("FORK").target("PARALLEL").and()
			.withJoin().sources(regions.stream().map(r -> r + "-END").toList()).target("JOIN").and()
			.withExternal().source("JOIN").target("DONE");
		for (String region : regions) {
			states = states.and().withStates().parent("PARALLEL").initial(region).stateEntry(region + "-END", sourceEntry);
			transitions.withExternal().source(region).target(region + "-END");
		}
		return builder.build();
	}
}
