package org.springframework.statemachine.support;

import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.action.Action;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.config.StateMachineBuilder.Builder;
import org.springframework.statemachine.config.builders.StateMachineTransitionConfigurer;
import org.springframework.statemachine.config.configurers.StateConfigurer.History;
import reactor.core.publisher.Mono;

public class PssmProbeTests {
	interface Cfg { void on(Builder<String, String> b, List<String> log) throws Exception; }
	static Action<String, String> a(List<String> l, String s) { return c -> l.add(s); }
	static void ext(StateMachineTransitionConfigurer<String, String> t, String s, String z, String e, String owner) throws Exception {
		var x = t.withExternal().source(s).target(z); if (e != null) { x.event(e); } if (owner != null) { x.state(owner); } x.and();
	}
	void probe(String name, Cfg cfg, String... events) throws Exception {
		List<String> log = Collections.synchronizedList(new ArrayList<>());
		StringBuffer out = new StringBuffer();
		Thread th = new Thread(() -> { try {
			Builder<String, String> b = StateMachineBuilder.builder();
			b.configureConfiguration().withConfiguration().autoStartup(false);
			cfg.on(b, log);
			StateMachine<String, String> sm = b.build();
			sm.startReactively().block(Duration.ofSeconds(5)); Thread.sleep(60);
			out.append("start=" + sm.getState().getIds() + log); log.clear();
			for (String e : events) {
				var rs = sm.sendEvent(Mono.just(MessageBuilder.withPayload(e).build())).collectList().block(Duration.ofSeconds(4));
				Thread.sleep(250);
				out.append("  " + e + ":" + rs.stream().map(r -> r.getResultType().name()).toList() + "=" + sm.getState().getIds() + log); log.clear();
			}
		} catch (Throwable x) { out.append(" EXC " + x); } });
		th.setDaemon(true); th.start(); th.join(8000);
		System.out.println("PROBE " + name + " | " + out + (th.isAlive() ? " HANG" : ""));
	}

	/** IDLE -> S1{ S11{ A, B, AE }, S12, SE }, deep or shallow history in S1. */
	Cfg hist(History h, boolean own, boolean ends, String histOwnerState) {
		return (b, l) -> {
			var s = b.configureStates();
			s.withStates().initial("IDLE").state("S1").state("OUT").state("DONE")
				.stateEntry("S1", a(l, "+S1")).and()
				.withStates().parent("S1").initial("S11").state("S11").state("S12").history("H", h).end("SE")
				.stateEntry("S11", a(l, "+S11")).and()
				.withStates().parent("S11").initial("A").state("A").state("B").end("AE")
				.stateEntry("A", a(l, "+A")).stateEntry("B", a(l, "+B"));
			var t = b.configureTransitions();
			ext(t, "IDLE", "S1", "GO", null);
			ext(t, "A", "B", "NEXT", own ? "S11" : null);
			ext(t, "B", "AE", "END", own ? "S11" : null);
			ext(t, "S1", "OUT", "LEAVE", null);
			ext(t, "OUT", "H", "BACK", null);
			ext(t, "OUT", "S1", "PLAIN", null);
			ext(t, "S1", "H", "SELF", null);
			if (ends) { ext(t, "S11", "SE", null, own ? "S1" : null); ext(t, "S1", "DONE", null, null); }
		};
	}

	@Test
	void probes() throws Exception {
		for (boolean own : new boolean[] { false, true }) {
			for (History h : new History[] { History.DEEP, History.SHALLOW }) {
				String n = h + (own ? " own" : " noown");
				probe("H leave/back " + n, hist(h, own, false, null), "GO", "NEXT", "LEAVE", "BACK", "END");
				probe("H self       " + n, hist(h, own, false, null), "GO", "NEXT", "SELF", "END");
				probe("H ends back  " + n, hist(h, own, true, null), "GO", "NEXT", "LEAVE", "BACK", "NEXT", "END");
				probe("H ends self  " + n, hist(h, own, true, null), "GO", "NEXT", "SELF", "NEXT", "END");
			}
			probe("H ends plain re-entry own=" + own, hist(History.DEEP, own, true, null), "GO", "NEXT", "LEAVE", "PLAIN", "NEXT", "END");
			probe("H ends first visit    own=" + own, hist(History.DEEP, own, true, null), "GO", "NEXT", "END");
			boolean o = own;
			probe("D nested transition vs parent deferral own=" + own, (b, l) -> {
				b.configureStates().withStates().initial("S1").state("S1", "E").state("S2").and()
					.withStates().parent("S1").initial("S11").state("S11").state("S12");
				var t = b.configureTransitions();
				ext(t, "S11", "S12", "E", o ? "S1" : null); ext(t, "S1", "S2", "X", null);
			}, "E", "X");
			probe("D recall, both nested in P own=" + own, (b, l) -> {
				b.configureStates().withStates().initial("P").state("P").and()
					.withStates().parent("P").initial("S1").state("S1", "E").state("S2").state("S3");
				var t = b.configureTransitions();
				ext(t, "S1", "S2", "X", o ? "P" : null); ext(t, "S2", "S3", "E", o ? "P" : null);
			}, "E", "X");
			probe("R child to parent re-entry own=" + own, (b, l) -> {
				b.configureStates().withStates().initial("S1").state("S1").stateEntry("S1", a(l, "+S1")).stateExit("S1", a(l, "-S1")).and()
					.withStates().parent("S1").initial("S11").state("S11").state("S12")
					.stateEntry("S11", a(l, "+S11")).stateExit("S11", a(l, "-S11")).stateEntry("S12", a(l, "+S12")).stateExit("S12", a(l, "-S12"));
				var t = b.configureTransitions();
				ext(t, "S11", "S12", "N", o ? "S1" : null); ext(t, "S12", "S1", "UP", null);
			}, "N", "UP", "N");
			for (String ev : new String[] { null, "X" }) {
				probe("X exit point own=" + own + " event=" + ev, (b, l) -> {
					b.configureStates().withStates().initial("I").state("S1").state("Z").and()
						.withStates().parent("S1").initial("S11").state("S11").exit("EX");
					var t = b.configureTransitions();
					ext(t, "I", "S1", "GO", null); ext(t, "S11", "EX", ev, o ? "S1" : null); t.withExit().source("EX").target("Z");
				}, "GO", "X");
			}
		}
		for (boolean own : new boolean[] { false, true }) {
			String o = own ? "S1" : null;
			probe("C one level own=" + own, (b, l) -> {
				b.configureStates().withStates().initial("S1").state("S1").state("DONE").and().withStates().parent("S1").initial("A").state("A").end("F");
				var t = b.configureTransitions(); ext(t, "A", "F", "E", o); ext(t, "S1", "DONE", null, null);
			}, "E");
			probe("C two regions own=" + own, (b, l) -> {
				b.configureStates().withStates().initial("S1").state("S1").state("DONE").and().withStates().parent("S1").initial("A").state("A").end("AF")
					.and().withStates().parent("S1").initial("B").state("B").end("BF");
				var t = b.configureTransitions(); ext(t, "A", "AF", "E", o); ext(t, "B", "BF", "E", o); ext(t, "S1", "DONE", null, null);
			}, "E", "E");
			probe("C two levels, only inner owned=" + own, (b, l) -> {
				b.configureStates().withStates().initial("S1").state("S1").state("DONE").and().withStates().parent("S1").initial("S11").state("S11").state("S12")
					.and().withStates().parent("S11").initial("A").state("A").end("F");
				var t = b.configureTransitions(); ext(t, "A", "F", "E", own ? "S11" : null); ext(t, "S11", "S12", null, null);
			}, "E");
			probe("H one level flat history own=" + own, (b, l) -> {
				b.configureStates().withStates().initial("S1").state("S1").state("OUT").and().withStates().parent("S1").initial("A").state("A").state("B").history("H", History.SHALLOW);
				var t = b.configureTransitions(); ext(t, "A", "B", "N", o); ext(t, "S1", "OUT", "LEAVE", null); ext(t, "OUT", "H", "BACK", null);
			}, "N", "LEAVE", "BACK");
		}
		for (boolean own : new boolean[] { false, true }) {
			String o = own ? "S1" : null;
			for (boolean start : new boolean[] { false, true }) {
				for (String ev2 : new String[] { "E", "E2" }) {
					probe("T two regions atStart=" + start + " events=E," + ev2 + " own=" + own, (b, l) -> {
						b.configureStates().withStates().initial(start ? "S1" : "I").state("S1").state("DONE").and().withStates().parent("S1").initial("A").state("A").end("AF")
							.and().withStates().parent("S1").initial("B").state("B").end("BF");
						var t = b.configureTransitions(); if (!start) { ext(t, "I", "S1", "GO", null); }
						ext(t, "A", "AF", "E", o); ext(t, "B", "BF", ev2, o); ext(t, "S1", "DONE", null, null);
					}, start ? new String[] { "E", "E2" } : new String[] { "GO", "E", "E2" });
				}
			}
		}
		probe("D recall flat", (b, l) -> {
			b.configureStates().withStates().initial("S1").state("S1", "E").state("S2").state("S3");
			var t = b.configureTransitions(); ext(t, "S1", "S2", "X", null); ext(t, "S2", "S3", "E", null);
		}, "E", "X");
		probe("X exit point two regions", (b, l) -> {
			b.configureStates().withStates().initial("S1").state("S1").state("Z").and()
				.withStates().parent("S1").initial("A1").state("A1").exit("EX").and()
				.withStates().parent("S1").initial("B1").state("B1");
			var t = b.configureTransitions(); ext(t, "A1", "EX", "A", null); ext(t, "B1", "EX", "B", null); t.withExit().source("EX").target("Z");
		}, "A", "B");
		probe("N entry point without withEntry", (b, l) -> {
			b.configureStates().withStates().initial("I").state("S1").and()
				.withStates().parent("S1").initial("S11").state("S11").entry("EN");
			var t = b.configureTransitions(); ext(t, "I", "EN", "GO", null);
		}, "GO", "GO");
	}
}
