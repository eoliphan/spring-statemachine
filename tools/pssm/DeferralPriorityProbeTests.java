package org.springframework.statemachine.support;

import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.*;
import org.springframework.statemachine.action.Action;
import org.springframework.statemachine.config.StateMachineBuilder;
import reactor.core.publisher.Mono;

@Timeout(30)
public class DeferralPriorityProbeTests {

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
		var own = builder();
		own.configureStates().withStates().initial("A").state("A", "E").state("B").state("C");
		own.configureTransitions().withExternal().source("A").target("B").event("E").and()
			.withExternal().source("A").target("C").event("X");
		run("same state defers E and has a transition on E", own.build(), "E");

		var nested = builder();
		nested.configureStates().withStates().initial("P").state("P", "E").and()
			.withStates().parent("P").initial("A").state("A").state("B");
		nested.configureTransitions().withExternal().source("A").target("B").event("E");
		run("parent defers E, nested state has a transition on E", nested.build(), "E");

		var inner = builder();
		inner.configureStates().withStates().initial("P").state("P").state("OUT").and()
			.withStates().parent("P").initial("A").state("A", "E");
		inner.configureTransitions().withExternal().source("P").target("OUT").event("E");
		run("control: nested state defers E, parent has a transition on E", inner.build(), "E");
	}
}
