package org.springframework.statemachine.support;

import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.*;
import org.springframework.statemachine.action.Action;
import org.springframework.statemachine.config.StateMachineBuilder;
import reactor.core.publisher.Mono;

@Timeout(30)
public class ParentReentryProbeTests {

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
		for (String source : List.of("B", "OUT")) {
			var b = builder();
			b.configureStates().withStates().initial("P").state("P").state("OUT")
				.stateEntry("P", say("entry P")).stateExit("P", say("exit P")).and()
				.withStates().parent("P").initial("A").state("A").state("B")
				.stateEntry("A", say("entry A")).stateExit("A", say("exit A"))
				.stateEntry("B", say("entry B")).stateExit("B", say("exit B"));
			b.configureTransitions().withExternal().source("A").target("B").event("NEXT").and()
				.withExternal().source("P").target("OUT").event("LEAVE").and()
				.withExternal().source(source).target("P").event("BACK");
			run("back to P from " + source, b.build(),
				source.equals("B") ? new String[] { "NEXT", "BACK" } : new String[] { "NEXT", "LEAVE", "BACK" });
		}
	}
}
