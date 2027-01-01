package org.springframework.statemachine.support;

import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.action.Action;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.config.configurers.StateConfigurer.History;
import org.springframework.statemachine.guard.Guard;
import reactor.core.publisher.Mono;

/** Builds each extracted PSSM model with the Spring DSL, sends its events and compares the trace. */
public class PssmRunnerTests {
	record V(String id, String parent, int region, String kind, List<String> defers, List<String> entry, List<String> exit, List<String> act) { }
	record T(String src, String tgt, String kind, List<String> events, List<String> effect, String guard) { }
	static class Model { String name; List<String> events; Set<String> expect = new LinkedHashSet<>(); Map<String, V> v = new LinkedHashMap<>(); List<T> t = new ArrayList<>(); }
	static class Unsupported extends RuntimeException { Unsupported(String s) { super(s); } }
	static List<String> split(String s, String d) { return s.isEmpty() ? List.of() : List.of(s.split(d)); }

	static List<Model> load() throws Exception {
		List<Model> r = new ArrayList<>(); Model m = null;
		for (String line : Files.readAllLines(Path.of(System.getenv("PSSM_TESTS")))) {
			String[] f = line.split("\t", -1);
			switch (f[0]) {
				case "TEST" -> { m = new Model(); m.name = f[1]; r.add(m); }
				case "EVENTS" -> m.events = split(f[1], ",");
				case "EXPECT" -> m.expect.add(f[1]);
				case "V" -> m.v.put(f[1], new V(f[1], f[2], Integer.parseInt(f[3]), f[4], split(f[5], ","), split(f[6], "\\|"), split(f[7], "\\|"), split(f[8], "\\|")));
				case "T" -> m.t.add(new T(f[1], f[2], f[3], split(f[4], ","), split(f[5], "\\|"), f[6]));
			}
		}
		return r;
	}

	List<String> log;
	Set<String> dropped;
	Action<String, String> act(List<String> s) { List<String> l = log; return c -> l.addAll(s); }
	void drop(T t) { dropped.addAll(t.effect); }
	static Guard<String, String> guard(String g) { return g.isEmpty() || g.equals("else") ? null : c -> g.equals("True"); }

	static final boolean EXITOWN = "exit".equals(System.getenv("PSSM_OWNER"));
	static final boolean OWN = !"none".equals(System.getenv("PSSM_OWNER"));
	/** Owning state for a transition whose ends are in the same region; otherwise the root machine owns it. */
	static String owner(Model m, T t) {
		V a = m.v.get(t.src), z = m.v.get(t.tgt);
		return OWN && (EXITOWN || !z.kind.equals("exitPoint")) && !a.parent.isEmpty() && a.parent.equals(z.parent) && a.region == z.region ? a.parent : null;
	}

	StateMachine<String, String> build(Model m) throws Exception {
		StateMachineBuilder.Builder<String, String> b = StateMachineBuilder.builder();
		b.configureConfiguration().withConfiguration().autoStartup(false);
		Map<String, List<V>> regions = new LinkedHashMap<>();
		m.v.values().forEach(v -> regions.computeIfAbsent(v.parent + "#" + v.region, k -> new ArrayList<>()).add(v));
		var states = b.configureStates();
		for (var e : regions.entrySet()) {
			var c = states.withStates();
			String parent = e.getValue().get(0).parent;
			if (!parent.isEmpty()) { c.parent(parent).region(e.getKey()); }
			boolean initial = false;
			List<V> ordered = new ArrayList<>(e.getValue());
			ordered.sort(Comparator.comparing(v -> !v.kind.equals("initial")));
			for (V v : ordered) {
				switch (v.kind) {
					case "initial" -> {
						T t = m.t.stream().filter(x -> x.src.equals(v.id)).findFirst().orElseThrow(() -> new Unsupported("initial without transition"));
						V tgt = m.v.get(t.tgt);
						if (!tgt.kind.equals("state") || !tgt.parent.equals(v.parent) || tgt.region != v.region) { throw new Unsupported("initial transition to " + tgt.kind + " or nested state"); }
						if (t.effect.isEmpty()) { c.initial(t.tgt); } else { c.initial(t.tgt, act(t.effect)); }
						initial = true;
					}
					case "state" -> {
						if (v.defers.isEmpty()) { c.state(v.id); } else { c.state(v.id, v.defers.toArray(new String[0])); }
						if (!v.entry.isEmpty()) { c.stateEntry(v.id, act(v.entry)); }
						if (!v.exit.isEmpty()) { c.stateExit(v.id, act(v.exit)); }
						if (!v.act.isEmpty()) { c.stateDo(v.id, act(v.act)); }
					}
					case "final" -> c.end(v.id);
					case "choice" -> c.choice(v.id);
					case "junction" -> c.junction(v.id);
					case "fork" -> c.fork(v.id);
					case "join" -> c.join(v.id);
					case "shallowHistory" -> c.history(v.id, History.SHALLOW);
					case "deepHistory" -> c.history(v.id, History.DEEP);
					case "entryPoint" -> c.entry(v.id);
					case "exitPoint" -> c.exit(v.id);
					default -> throw new Unsupported(v.kind + " pseudostate");
				}
			}
			if (!initial) { throw new Unsupported("region without an initial state"); }
			c.and();
		}
		var tr = b.configureTransitions();
		Map<String, List<T>> bySrc = new LinkedHashMap<>();
		m.t.forEach(t -> bySrc.computeIfAbsent(t.src, k -> new ArrayList<>()).add(t));
		for (var e : bySrc.entrySet()) {
			String src = e.getKey(); List<T> ts = e.getValue();
			switch (m.v.get(src).kind) {
				case "initial" -> { }
				case "fork" -> { var f = tr.withFork().source(src); for (T t : ts) { f.target(t.tgt); drop(t); } f.and(); }
				case "entryPoint" -> { for (T t : ts) { tr.withEntry().source(src).target(t.tgt).and(); drop(t); } }
				case "exitPoint" -> { if (ts.size() > 1) { throw new Unsupported("exit point with several transitions"); } tr.withExit().source(src).target(ts.get(0).tgt).and(); drop(ts.get(0)); }
				case "shallowHistory", "deepHistory" -> { for (T t : ts) { tr.withHistory().source(src).target(t.tgt).and(); drop(t); } }
				case "choice", "junction" -> {
					boolean choice = m.v.get(src).kind.equals("choice");
					List<T> g = ts.stream().filter(t -> guard(t.guard) != null).collect(Collectors.toList());
					List<T> o = ts.stream().filter(t -> guard(t.guard) == null).collect(Collectors.toList());
					var ch = choice ? tr.withChoice().source(src) : null; var ju = choice ? null : tr.withJunction().source(src);
					for (int i = 0; i < g.size(); i++) {
						T t = g.get(i);
						if (choice) { if (i == 0) { ch.first(t.tgt, guard(t.guard), act(t.effect)); } else { ch.then(t.tgt, guard(t.guard), act(t.effect)); } }
						else { if (i == 0) { ju.first(t.tgt, guard(t.guard), act(t.effect)); } else { ju.then(t.tgt, guard(t.guard), act(t.effect)); } }
					}
					if (!o.isEmpty()) { if (choice) { ch.last(o.get(0).tgt, act(o.get(0).effect)); } else { ju.last(o.get(0).tgt, act(o.get(0).effect)); } }
					if (choice) { ch.and(); } else { ju.and(); }
				}
				default -> {
					for (T t : ts) {
						if (m.v.get(t.tgt).kind.equals("join")) {
							if (!t.events.isEmpty()) { throw new Unsupported("event on a transition into a join"); }
							drop(t); continue;
						}
						for (String ev : t.events.isEmpty() ? Collections.singletonList((String) null) : t.events) {
							if (t.kind.equals("internal")) {
								var x = tr.withInternal().source(src).state(owner(m, t)); if (ev != null) { x.event(ev); } if (guard(t.guard) != null) { x.guard(guard(t.guard)); } if (!t.effect.isEmpty()) { x.action(act(t.effect)); } x.and();
							} else if (t.kind.equals("local")) {
								var x = tr.withLocal().source(src).target(t.tgt).state(owner(m, t)); if (ev != null) { x.event(ev); } if (guard(t.guard) != null) { x.guard(guard(t.guard)); } if (!t.effect.isEmpty()) { x.action(act(t.effect)); } x.and();
							} else {
								var x = tr.withExternal().source(src).target(t.tgt).state(owner(m, t)); if (ev != null) { x.event(ev); } if (guard(t.guard) != null) { x.guard(guard(t.guard)); } if (!t.effect.isEmpty()) { x.action(act(t.effect)); } x.and();
							}
						}
					}
				}
			}
		}
		for (V v : m.v.values()) {
			if (v.kind.equals("join")) {
				var j = tr.withJoin(); m.t.stream().filter(t -> t.tgt.equals(v.id)).forEach(t -> j.source(t.src)); j.target(v.id).and();
			}
		}
		return b.build();
	}

	static String without(String trace, java.util.function.Predicate<String> p) {
		return Arrays.stream(trace.split("::")).filter(x -> !x.isEmpty() && !p.test(x)).collect(Collectors.joining("::"));
	}
	static List<String> sorted(String t) { List<String> l = new ArrayList<>(List.of(t.split("::"))); Collections.sort(l); return l; }

	@Test
	void run() throws Exception {
		Map<String, Integer> sum = Collections.synchronizedMap(new TreeMap<>());
		String only = System.getenv("PSSM_ONLY");
		for (Model m : load()) {
			if (only != null && !only.equals(m.name)) { continue; }
			Thread th = new Thread(() -> { try { new PssmRunnerTests().one(m, sum); } catch (Exception e) { throw new RuntimeException(e); } });
			th.setDaemon(true); th.start(); th.join(8000);
			if (th.isAlive()) { System.out.println("RUN " + m.name + " | HANG"); sum.merge("HANG", 1, Integer::sum); }
		}
		System.out.println("RUN SUMMARY " + sum);
	}

	void one(Model m, Map<String, Integer> sum) throws Exception {
		{
			log = Collections.synchronizedList(new ArrayList<>()); dropped = new HashSet<>();
			String verdict, got = "", cfg = "";
			try {
				StateMachine<String, String> sm = build(m);
				sm.startReactively().block(Duration.ofSeconds(5));
				Thread.sleep(60);
				for (String e : m.events) {
					var rs = sm.sendEvent(Mono.just(MessageBuilder.withPayload(e).build())).collectList().block(Duration.ofSeconds(5));
					for (var r : rs) { try { r.complete().block(Duration.ofSeconds(1)); } catch (Exception x) { cfg += " " + x.getClass().getSimpleName(); } }
					Thread.sleep(80);
					cfg += " " + e + "->" + (sm.getState() == null ? null : sm.getState().getIds());
				}
				got = String.join("::", log);
				String g = got;
				Set<String> ex = m.expect.stream().map(x -> without(x, dropped::contains)).collect(Collectors.toCollection(LinkedHashSet::new));
				java.util.function.Predicate<String> eff = x -> x.contains("(effect)");
				if (ex.contains(g)) { verdict = "MATCH"; }
				else if (ex.stream().anyMatch(x -> without(x, eff).equals(without(g, eff)) && sorted(x).equals(sorted(g)))) { verdict = "EFFECT-ORDER"; }
				else if (ex.stream().anyMatch(x -> sorted(x).equals(sorted(g)))) { verdict = "OTHER-ORDER"; }
				else { verdict = "DIFF"; }
				if (!dropped.isEmpty()) { verdict += " (adapted)"; }
				sm.stopReactively().block(Duration.ofSeconds(5));
			} catch (Unsupported x) { verdict = "UNSUPPORTED " + x.getMessage(); }
			catch (Throwable x) { Throwable y = x; while (y.getCause() != null) { y = y.getCause(); } StackTraceElement at = y.getStackTrace()[0]; verdict = "BUILD-ERROR " + y + " at " + at; }
			sum.merge(verdict.split(" ")[0], 1, Integer::sum);
			System.out.println("RUN " + m.name + " | " + verdict);
			if (!verdict.startsWith("MATCH") && !verdict.startsWith("UNSUPP") && !verdict.startsWith("BUILD")) {
				System.out.println("RUN    got " + got); for (String x : m.expect) { System.out.println("RUN    exp " + x); if (m.expect.size() > 3) { System.out.println("RUN    exp2 " + m.expect.stream().skip(1).findFirst().get() + " (+" + (m.expect.size() - 2) + " alternatives)"); break; } }
				System.out.println("RUN    cfg" + cfg);
			}
		}
	}
}
