package org.springframework.statemachine.support;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.config.StateMachineBuilder.Builder;
import org.springframework.statemachine.config.builders.StateMachineTransitionConfigurer;
import org.springframework.statemachine.config.configurers.StateConfigurer.History;
import reactor.core.publisher.Mono;

public class TransitionOwnerProbeTests {

	interface Model { void configure(Builder<String, String> b, String owner) throws Exception; }

	static void add(StateMachineTransitionConfigurer<String, String> t, String from, String to, String event, String owner) throws Exception {
		var x = t.withExternal().source(from).target(to);
		if (event != null) { x.event(event); }
		if (owner != null) { x.state(owner); }
		x.and();
	}

	void probe(String name, Model model, String... events) throws Exception {
		for (String owner : new String[] { null, "P" }) {
			StringBuffer out = new StringBuffer();
			Thread th = new Thread(() -> {
				try {
					Builder<String, String> b = StateMachineBuilder.builder();
					b.configureConfiguration().withConfiguration().autoStartup(false);
					model.configure(b, owner);
					StateMachine<String, String> m = b.build();
					m.startReactively().block(Duration.ofSeconds(5));
					Thread.sleep(200);
					out.append("start=" + m.getState().getIds());
					for (String e : events) {
						m.sendEvent(Mono.just(MessageBuilder.withPayload(e).build())).collectList().block(Duration.ofSeconds(5));
						Thread.sleep(200);
						out.append(" " + e + "=" + m.getState().getIds());
					}
				} catch (Throwable x) { out.append(" " + x); }
			});
			th.setDaemon(true);
			th.start();
			th.join(8000);
			System.out.println("PROBE " + name + " owner=" + owner + " | " + out + (th.isAlive() ? " NEVER RETURNS" : ""));
		}
	}

	@Test
	void probes() throws Exception {
		probe("one event, two regions", (b, o) -> {
			b.configureStates().withStates().initial("P").state("P").and()
				.withStates().parent("P").initial("A1").state("A2").and()
				.withStates().parent("P").initial("B1").state("B2");
			var t = b.configureTransitions();
			add(t, "A1", "A2", "E", o); add(t, "B1", "B2", "E", o);
		}, "E");
		probe("nested end completes parent", (b, o) -> {
			b.configureStates().withStates().initial("P").state("P").state("DONE").and()
				.withStates().parent("P").initial("A").state("A").end("F");
			var t = b.configureTransitions();
			add(t, "A", "F", "E", o); add(t, "P", "DONE", null, null);
		}, "E");
		probe("deep history", (b, o) -> {
			b.configureStates().withStates().initial("P").state("P").state("OUT").and()
				.withStates().parent("P").initial("N").state("N").history("H", History.DEEP).and()
				.withStates().parent("N").initial("A").state("A").state("B");
			var t = b.configureTransitions();
			add(t, "A", "B", "NEXT", o == null ? null : "N");
			add(t, "P", "OUT", "LEAVE", null); add(t, "OUT", "H", "BACK", null);
		}, "NEXT", "LEAVE", "BACK");
		probe("parent to its own history", (b, o) -> {
			b.configureStates().withStates().initial("P").state("P").and()
				.withStates().parent("P").initial("N").state("N").history("H", History.DEEP).and()
				.withStates().parent("N").initial("A").state("A").state("B");
			var t = b.configureTransitions();
			add(t, "A", "B", "NEXT", o == null ? null : "N"); add(t, "P", "H", "SELF", null);
		}, "NEXT", "SELF", "NEXT");
		probe("deferred event recalled, two regions", (b, o) -> {
			b.configureStates().withStates().initial("P").state("P").and()
				.withStates().parent("P").initial("S1").state("S1", "E").state("S2").state("S3").and()
				.withStates().parent("P").initial("R").state("R");
			var t = b.configureTransitions();
			add(t, "S1", "S2", "X", o); add(t, "S2", "S3", "E", o);
		}, "E", "X");
		probe("deferred event recalled", (b, o) -> {
			b.configureStates().withStates().initial("P").state("P").and()
				.withStates().parent("P").initial("S1").state("S1", "E").state("S2").state("S3");
			var t = b.configureTransitions();
			add(t, "S1", "S2", "X", o); add(t, "S2", "S3", "E", o);
		}, "E", "X");
		for (String event : new String[] { "X", null }) {
			probe("exit point, event " + event, (b, o) -> {
				b.configureStates().withStates().initial("I").state("P").state("Z").and()
					.withStates().parent("P").initial("A").state("A").exit("EX");
				var t = b.configureTransitions();
				add(t, "I", "P", "GO", null); add(t, "A", "EX", event, o);
				t.withExit().source("EX").target("Z");
			}, "GO", "X");
		}
	}
}
