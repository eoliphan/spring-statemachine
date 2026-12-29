package org.springframework.statemachine.support;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.region.RegionExecutionPolicy;
import reactor.core.publisher.Mono;

public class RegionStartProbeTests {

	@Test
	void probe() throws Exception {
		for (RegionExecutionPolicy policy : RegionExecutionPolicy.values()) {
			for (String initial : List.of("P", "I")) {
				StateMachineBuilder.Builder<String, String> b = StateMachineBuilder.builder();
				b.configureConfiguration().withConfiguration().autoStartup(false).regionExecutionPolicy(policy);
				b.configureStates().withStates().initial(initial).state("P").state("DONE").and()
					.withStates().parent("P").initial("A").state("A").end("AF").and()
					.withStates().parent("P").initial("B").state("B").end("BF");
				b.configureTransitions().withExternal().source("I".equals(initial) ? "I" : "DONE").target("P").event("GO").and()
					.withExternal().source("A").target("AF").event("EA").and()
					.withExternal().source("B").target("BF").event("EB").and()
					.withExternal().source("P").target("DONE");
				StateMachine<String, String> m = b.build();
				m.startReactively().block();
				Thread.sleep(200);
				String out = "start=" + m.getState().getIds();
				for (String e : "I".equals(initial) ? List.of("GO", "EA", "EB") : List.of("EA", "EB")) {
					m.sendEvent(Mono.just(MessageBuilder.withPayload(e).build())).collectList().block();
					Thread.sleep(200);
					out += " " + e + "=" + m.getState().getIds();
				}
				System.out.println("PROBE " + policy + " initial=" + initial + " | " + out);
			}
		}
	}
}
