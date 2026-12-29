package org.springframework.statemachine.support;

import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.*;
import org.springframework.statemachine.action.Action;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.persist.AbstractPersistingStateMachineInterceptor;
import reactor.core.publisher.Mono;

@Timeout(30)
public class UnsavedVariablesProbeTests {

	final List<String> log = Collections.synchronizedList(new ArrayList<>());

	Action<String, String> say(String text) { return c -> log.add(text); }

	StateMachineBuilder.Builder<String, String> builder() throws Exception {
		StateMachineBuilder.Builder<String, String> b = StateMachineBuilder.builder();
		b.configureConfiguration().withConfiguration().machineId("m").autoStartup(false);
		return b;
	}

	void run(String name, StateMachine<String, String> m, String... events) throws Exception {
		log.clear();
		m.startReactively().block();
		Thread.sleep(200);
		System.out.println("PROBE " + name + ": start " + m.getState().getIds() + " " + log);
		for (String e : events) {
			log.clear();
			var results = m.sendEvent(Mono.just(MessageBuilder.withPayload(e).build())).collectList().block();
			Thread.sleep(200);
			System.out.println("PROBE   " + e + " " + results.stream().map(r -> r.getResultType()).toList()
				+ " " + m.getState().getIds() + " " + log);
		}
	}

	@Test
	void probe() throws Exception {
		var b = builder();
		b.configureStates().withStates().initial("A").state("A")
			.stateExit("A", set("exit")).stateEntry("B", set("entry")).state("C");
		b.configureTransitions().withExternal().source("A").target("B").event("GO").action(set("transition")).and()
			.withInternal().source("B").event("IN").action(set("internal")).and()
			.withExternal().source("B").target("C").event("NEXT");
		StateMachine<String, String> m = b.build();
		var store = new AbstractPersistingStateMachineInterceptor<String, String, Object>() {
			@Override
			public void write(StateMachineContext<String, String> c, Object key) {
				log.add("SAVE " + c.getState() + " " + new TreeMap<>(c.getExtendedState().getVariables()));
			}

			@Override
			public StateMachineContext<String, String> read(Object key) { return null; }
		};
		m.getStateMachineAccessor().doWithAllRegions(f -> f.addStateMachineInterceptor(store));
		run("variables in each save", m, "GO", "IN", "NEXT");
	}

	Action<String, String> set(String name) {
		return c -> {
			log.add(name + " action");
			c.getExtendedState().getVariables().put(name, 1);
		};
	}
}
