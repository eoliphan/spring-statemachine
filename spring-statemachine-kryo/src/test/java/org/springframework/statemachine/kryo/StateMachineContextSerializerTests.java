/*
 * Copyright 2018-2020 the original author or authors.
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
package org.springframework.statemachine.kryo;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.statemachine.StateMachineContext;
import org.springframework.statemachine.support.DefaultExtendedState;
import org.springframework.statemachine.support.DefaultStateMachineContext;

import com.esotericsoftware.kryo.Kryo;
import com.esotericsoftware.kryo.Serializer;
import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;

/**
 * Tests for {@link StateMachineContextSerializer}.
 * <p>
 * When StateMachineContextSerializer structure is changes, copy previous
 * version here and test raw bytes from old serializer against new one and other
 * combinations as needed.
 *
 * @author Janne Valkealahti
 *
 */
public class StateMachineContextSerializerTests {

	@Test
	public void testAnonymousContextWithChilds() {
		// Contexts without ids: the id of a parent with inline children is optional.
		Kryo kryo = new Kryo();
		StateMachineContextSerializer<String, String> serializer = new StateMachineContextSerializer<>();
		kryo.addDefaultSerializer(StateMachineContext.class, serializer);

		StateMachineContext<String, String> child = new DefaultStateMachineContext<String, String>(new ArrayList<>(), "child", "event1",
				new HashMap<String, Object>(), new DefaultExtendedState());
		List<StateMachineContext<String, String>> childs = new ArrayList<>();
		childs.add(child);
		StateMachineContext<String, String> root = new DefaultStateMachineContext<String, String>(childs, "root", "event2",
				new HashMap<String, Object>(), new DefaultExtendedState());

		ByteArrayOutputStream outStream = new ByteArrayOutputStream();
		Output output = new Output(outStream);
		kryo.writeClassAndObject(output, root);
		output.flush();

		Input input = new Input(new ByteArrayInputStream(outStream.toByteArray()));
		kryo.readClassAndObject(input);
	}

	@SuppressWarnings("unchecked")
	@Test
	public void testContextWithChilds() {
		Kryo kryo = new Kryo();
		StateMachineContextSerializer<String, String> serializer = new StateMachineContextSerializer<>();
		kryo.addDefaultSerializer(StateMachineContext.class, serializer);

		StateMachineContext<String, String> child1 = new DefaultStateMachineContext<>(
				new ArrayList<>(List.of("ref-1")), new ArrayList<>(), "child1", "event1",
				new HashMap<>(Map.of("h1", "v1")),
				new DefaultExtendedState(new HashMap<>(Map.of("k1", "val1"))),
				new HashMap<>(Map.of("H1", "S11")), "child-id-1");
		StateMachineContext<String, String> child2 = new DefaultStateMachineContext<>(
				new ArrayList<>(List.of("ref-2")), new ArrayList<>(), "child2", "event2",
				new HashMap<>(Map.of("h2", "v2")),
				new DefaultExtendedState(new HashMap<>(Map.of("k2", "val2"))),
				new HashMap<>(Map.of("H2", "S22")), "child-id-2");
		// Default extended state is backed by an observable map, unlike the populated children.
		StateMachineContext<String, String> child3 = new DefaultStateMachineContext<>(new ArrayList<>(), "child3",
				"event3", new HashMap<>(), new DefaultExtendedState());
		List<StateMachineContext<String, String>> childs = new ArrayList<>();
		childs.add(child1);
		childs.add(child2);
		childs.add(child3);
		StateMachineContext<String, String> root = new DefaultStateMachineContext<>(
				new ArrayList<>(List.of("root-ref")), childs, "root", "root-event",
				new HashMap<>(Map.of("rootHeader", "rootValue")),
				new DefaultExtendedState(new HashMap<>(Map.of("rootKey", "rootVar"))),
				new HashMap<>(Map.of("S2", "S22")), "root-id");

		ByteArrayOutputStream outStream = new ByteArrayOutputStream();
		Output output = new Output(outStream);
		kryo.writeClassAndObject(output, root);
		output.flush();

		byte[] bytes = outStream.toByteArray();
		byte[] original = bytes.clone();
		Input input = new Input(new ByteArrayInputStream(bytes));
		StateMachineContext<String, String> decoded = (StateMachineContext<String, String>) kryo.readClassAndObject(input);

		assertThat(bytes).containsExactly(original);
		assertThat(decoded).isEqualTo(root);
		assertThat(decoded.getId()).isEqualTo("root-id");
		assertThat(decoded.getState()).isEqualTo("root");
		assertThat(decoded.getEvent()).isEqualTo("root-event");
		assertThat(decoded.getEventHeaders()).containsExactlyEntriesOf(Map.of("rootHeader", "rootValue"));
		assertThat(decoded.getExtendedState().getVariables()).containsExactlyEntriesOf(Map.of("rootKey", "rootVar"));
		assertThat(decoded.getHistoryStates()).containsExactlyEntriesOf(Map.of("S2", "S22"));
		assertThat(decoded.getChildReferences()).containsExactly("root-ref");
		assertThat(decoded.getChilds()).hasSize(3);
		assertThat(decoded.getChilds().get(0)).isNotEqualTo(decoded.getChilds().get(1));

		assertThat(decoded.getChilds().get(0)).satisfies(c -> {
			assertThat(c.getId()).isEqualTo("child-id-1");
			assertThat(c.getState()).isEqualTo("child1");
			assertThat(c.getEvent()).isEqualTo("event1");
			assertThat(c.getEventHeaders()).containsExactlyEntriesOf(Map.of("h1", "v1"));
			assertThat(c.getExtendedState().getVariables()).containsExactlyEntriesOf(Map.of("k1", "val1"));
			assertThat(c.getHistoryStates()).containsExactlyEntriesOf(Map.of("H1", "S11"));
			assertThat(c.getChildReferences()).containsExactly("ref-1");
			assertThat(c.getChilds()).isEmpty();
		});
		assertThat(decoded.getChilds().get(1)).satisfies(c -> {
			assertThat(c.getId()).isEqualTo("child-id-2");
			assertThat(c.getState()).isEqualTo("child2");
			assertThat(c.getEvent()).isEqualTo("event2");
			assertThat(c.getEventHeaders()).containsExactlyEntriesOf(Map.of("h2", "v2"));
			assertThat(c.getExtendedState().getVariables()).containsExactlyEntriesOf(Map.of("k2", "val2"));
			assertThat(c.getHistoryStates()).containsExactlyEntriesOf(Map.of("H2", "S22"));
			assertThat(c.getChildReferences()).containsExactly("ref-2");
			assertThat(c.getChilds()).isEmpty();
		});
		assertThat(decoded.getChilds().get(2)).satisfies(c -> {
			assertThat(c.getState()).isEqualTo("child3");
			assertThat(c.getEventHeaders()).isEmpty();
			assertThat(c.getExtendedState().getVariables()).isEmpty();
			assertThat(c.getChilds()).isEmpty();
		});
	}

	@SuppressWarnings("unchecked")
	@Test
	public void testContextFromInitialVersionToCurrent() {
		// test added for PR #722: childless root written by reconstructed V1
		// (7 fields, no childRefs) decoded by current V2 reader.
		// See docs/persistence-fixtures-and-replays.md for the two-child V1 replay (#18).
		Kryo kryoFrom = new Kryo();
		Kryo kryoTo = new Kryo();

		StateMachineContextSerializerV1<String, String> serializerV1 = new StateMachineContextSerializerV1<>();
		kryoFrom.addDefaultSerializer(StateMachineContext.class, serializerV1);

		StateMachineContext<String, String> rootFrom = new DefaultStateMachineContext<String, String>("root", "event2",
				new HashMap<>(Map.of("rootHeader", "rootValue")),
				new DefaultExtendedState(new HashMap<>(Map.of("rootKey", "rootVar"))),
				new HashMap<>(Map.of("S2", "S22")), "root-id");

		ByteArrayOutputStream outStreamFrom = new ByteArrayOutputStream();
		Output outputFrom = new Output(outStreamFrom);
		kryoFrom.writeClassAndObject(outputFrom, rootFrom);
		outputFrom.flush();

		StateMachineContextSerializer<String, String> serializerCurrent = new StateMachineContextSerializer<>();
		kryoTo.addDefaultSerializer(StateMachineContext.class, serializerCurrent);

		byte[] bytes = outStreamFrom.toByteArray();
		byte[] original = bytes.clone();
		Input inputTo = new Input(new ByteArrayInputStream(bytes));
		StateMachineContext<String, String> rootTo = (StateMachineContext<String, String>) kryoTo.readClassAndObject(inputTo);
		assertThat(bytes).containsExactly(original);
		assertThat(rootTo).isEqualTo(rootFrom);
		assertThat(rootTo.getId()).isEqualTo("root-id");
		assertThat(rootTo.getState()).isEqualTo("root");
		assertThat(rootTo.getEvent()).isEqualTo("event2");
		assertThat(rootTo.getEventHeaders()).containsExactlyEntriesOf(Map.of("rootHeader", "rootValue"));
		assertThat(rootTo.getExtendedState().getVariables()).containsExactlyEntriesOf(Map.of("rootKey", "rootVar"));
		assertThat(rootTo.getHistoryStates()).containsExactlyEntriesOf(Map.of("S2", "S22"));
		assertThat(rootTo.getChilds()).isEmpty();
		assertThat(rootTo.getChildReferences()).isEmpty();
	}

	@SuppressWarnings("unchecked")
	@Test
	public void testEmptyContextFromInitialVersionToCurrent() {
		// Original PR #722 input: childless V1 root with empty, non-null headers and
		// default extended state. An empty map must not decode as null.
		Kryo kryoFrom = new Kryo();
		kryoFrom.addDefaultSerializer(StateMachineContext.class, new StateMachineContextSerializerV1<>());
		StateMachineContext<String, String> rootFrom = new DefaultStateMachineContext<>("root", "event2",
				new HashMap<>(), new DefaultExtendedState());

		ByteArrayOutputStream out = new ByteArrayOutputStream();
		Output output = new Output(out);
		kryoFrom.writeClassAndObject(output, rootFrom);
		output.flush();

		Kryo kryoTo = new Kryo();
		kryoTo.addDefaultSerializer(StateMachineContext.class, new StateMachineContextSerializer<>());
		StateMachineContext<String, String> rootTo = (StateMachineContext<String, String>) kryoTo
				.readClassAndObject(new Input(new ByteArrayInputStream(out.toByteArray())));
		assertThat(rootTo).isEqualTo(rootFrom);
		assertThat(rootTo.getEventHeaders()).isNotNull().isEmpty();
		assertThat(rootTo.getExtendedState().getVariables()).isNotNull().isEmpty();
	}

	@SuppressWarnings("unchecked")
	@Test
	public void reconstructedV1WithTwoChildrenDecodesWithV1Reader() {
		// Reconstructed V1 writer (not independently sourced release bytes) with two
		// distinguishable children attached to root, followed by parent history and ID.
		Kryo kryoV1 = new Kryo();
		kryoV1.addDefaultSerializer(StateMachineContext.class, new StateMachineContextSerializerV1<>());

		StateMachineContext<String, String> child1 = new DefaultStateMachineContext<>(
				new ArrayList<>(), "S22", "open-left",
				new HashMap<>(Map.of("h1", "v1")),
				new DefaultExtendedState(new HashMap<>(Map.of("k1", "val1"))),
				new HashMap<>(Map.of("H2", "S22")), "root#L");
		StateMachineContext<String, String> child2 = new DefaultStateMachineContext<>(
				new ArrayList<>(), "S31", "open-right",
				new HashMap<>(Map.of("h2", "v2")),
				new DefaultExtendedState(new HashMap<>(Map.of("k2", "val2"))),
				new HashMap<>(Map.of("H3", "S31")), "root#R");
		List<StateMachineContext<String, String>> childs = new ArrayList<>();
		childs.add(child1);
		childs.add(child2);
		StateMachineContext<String, String> root = new DefaultStateMachineContext<>(
				childs, "S2", "switch",
				new HashMap<>(Map.of("rootHeader", "rootValue")),
				new DefaultExtendedState(new HashMap<>(Map.of("rootKey", "rootVar"))),
				new HashMap<>(Map.of("S2", "S22")), "root");

		ByteArrayOutputStream out = new ByteArrayOutputStream();
		Output output = new Output(out);
		kryoV1.writeClassAndObject(output, root);
		output.flush();

		byte[] bytes = out.toByteArray();
		byte[] original = bytes.clone();
		StateMachineContext<String, String> decoded = (StateMachineContext<String, String>) kryoV1
				.readClassAndObject(new Input(new ByteArrayInputStream(bytes)));

		assertThat(bytes).containsExactly(original);
		assertThat(decoded).isEqualTo(root);
		assertThat(decoded.getId()).isEqualTo("root");
		assertThat(decoded.getState()).isEqualTo("S2");
		assertThat(decoded.getEvent()).isEqualTo("switch");
		assertThat(decoded.getHistoryStates()).containsExactlyEntriesOf(Map.of("S2", "S22"));
		assertThat(decoded.getChildReferences()).isEmpty();
		assertThat(decoded.getChilds()).hasSize(2);
		assertThat(decoded.getChilds().get(0)).isNotEqualTo(decoded.getChilds().get(1));
		assertThat(decoded.getChilds().get(0).getId()).isEqualTo("root#L");
		assertThat(decoded.getChilds().get(0).getState()).isEqualTo("S22");
		assertThat(decoded.getChilds().get(0).getEvent()).isEqualTo("open-left");
		assertThat(decoded.getChilds().get(0).getHistoryStates()).containsExactlyEntriesOf(Map.of("H2", "S22"));
		assertThat(decoded.getChilds().get(1).getId()).isEqualTo("root#R");
		assertThat(decoded.getChilds().get(1).getState()).isEqualTo("S31");
		assertThat(decoded.getChilds().get(1).getEvent()).isEqualTo("open-right");
		assertThat(decoded.getChilds().get(1).getHistoryStates()).containsExactlyEntriesOf(Map.of("H3", "S31"));
	}

	/**
	 * Initial implementation of a StateMachineContextSerializer which is used to
	 * test read to current version.
	 */
	private static class StateMachineContextSerializerV1<S, E> extends Serializer<StateMachineContext<S, E>> {

		@Override
		public void write(Kryo kryo, Output output, StateMachineContext<S, E> context) {
			kryo.writeClassAndObject(output, context.getEvent());
			kryo.writeClassAndObject(output, context.getState());
			kryo.writeClassAndObject(output, context.getEventHeaders());
			kryo.writeClassAndObject(output, context.getExtendedState() != null ? context.getExtendedState().getVariables() : null);
			kryo.writeClassAndObject(output, context.getChilds());
			kryo.writeClassAndObject(output, context.getHistoryStates());
			kryo.writeClassAndObject(output, context.getId());
		}

		@SuppressWarnings("unchecked")
		@Override
		public StateMachineContext<S, E> read(Kryo kryo, Input input, Class<StateMachineContext<S, E>> clazz) {
			E event = (E) kryo.readClassAndObject(input);
			S state = (S) kryo.readClassAndObject(input);
			Map<String, Object> eventHeaders = (Map<String, Object>) kryo.readClassAndObject(input);
			Map<Object, Object> variables = (Map<Object, Object>) kryo.readClassAndObject(input);
			List<StateMachineContext<S, E>> childs = (List<StateMachineContext<S, E>>) kryo.readClassAndObject(input);
			Map<S, S> historyStates = (Map<S, S>) kryo.readClassAndObject(input);
			String id = (String) kryo.readClassAndObject(input);
			return new DefaultStateMachineContext<S, E>(childs, state, event, eventHeaders,
					new DefaultExtendedState(variables), historyStates, id);
		}
	}
}
