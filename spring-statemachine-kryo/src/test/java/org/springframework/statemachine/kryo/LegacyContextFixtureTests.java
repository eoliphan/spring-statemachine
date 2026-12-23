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
package org.springframework.statemachine.kryo;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Base64;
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
 * Pinned Kryo context fixtures and decoding characterization tests (#13).
 * <p>
 * Keeps current-writer output, reconstructed V1 bytes and independently
 * obtained release bytes strictly distinct. Source bytes are verified unchanged
 * across repeated reads in accordance with ADR 0002. See
 * {@code docs/persistence-fixtures-and-replays.md} for provenance,
 * regeneration steps and the isolated #18 failing replay.
 */
class LegacyContextFixtureTests {

	// Current-writer output pinned at f3e75af2 with production registrations.
	private static final String CURRENT_WRITER_INLINE_CHILD_F3E75AF2 =
			"AQADAVOyAAAUAQENAQADAVMysgAAFAEAEAEAAwFyb290I8wUAQAQAQEDAwMGAwFyb2/0FAEA";

	// Current-writer output pinned at f3e75af2 with production registrations.
	private static final String CURRENT_WRITER_REFERENCED_CHILDREN_F3E75AF2 =
			"AQADAVOyAAAUAQAQAQADAXJvb/QUAQIDAXJvb3QjzAMBcm9vdCPS";

	// Current-writer output pinned at a7788fb8 with production registrations
	// (unchanged production Kryo writer and defaults since f3e75af2).
	private static final String CURRENT_WRITER_TWO_INLINE_CHILDREN_A7788FB8 =
			"AQMBc3dpdGPoAwFTsgAAFAECDQEDAW9wZW4tbGVm9AMBUzKyAAAUAQAQAQEDAUiyAwgDAXJvb3QjzBQBAA0BAwFvcGVuLXJpZ2j0AwFTM7EAABQBABABAQMBSLMDEAMBcm9vdCPSFAEAEAEBAwQDCAMBcm9v9BQBAA==";

	// Reconstructed V1 output (synthetic 7-field serializer without childRefs,
	// production registrations at a7788fb8). Not independently obtained release bytes.
	private static final String RECONSTRUCTED_V1_TWO_INLINE_CHILDREN =
			"AQMBc3dpdGPoAwFTsgAAFAECDQEDAW9wZW4tbGVm9AMBUzKyAAAUAQAQAQEDAUiyAwgDAXJvb3QjzA0BAwFvcGVuLXJpZ2j0AwFTM7EAABQBABABAQMBSLMDDwMBcm9vdCPSEAEBAwQDCAMBcm9v9A==";

	private final KryoStateMachineSerialisationService<String, String> codec =
			new KryoStateMachineSerialisationService<>();

	@Test
	void inlineChildFollowedByParentFields() throws Exception {
		var child = context("root#L", "S22", null, List.of(), List.of(), Map.of());
		var saved = context("root", "S2", null, List.of(child), List.of(), Map.of("S2", "S22"));
		var root = roundTrip(saved, CURRENT_WRITER_INLINE_CHILD_F3E75AF2);
		assertThat(root.getEvent()).isNull();
		assertThat(root.getEventHeaders()).isNull();
		assertThat(root.getHistoryStates()).containsExactlyEntriesOf(Map.of("S2", "S22"));
		assertThat(root.getChildReferences()).isEmpty();
		assertThat(root.getChilds()).singleElement().satisfies(c -> {
			assertThat(c.getId()).isEqualTo("root#L");
			assertThat(c.getState()).isEqualTo("S22");
			assertThat(c.getEvent()).isNull();
			assertThat(c.getEventHeaders()).isNull();
			assertThat(c.getHistoryStates()).isEmpty();
			assertThat(c.getChildReferences()).isEmpty();
			assertThat(c.getChilds()).isEmpty();
		});
	}

	@Test
	void referencedChildren() throws Exception {
		var saved = context("root", "S2", null, List.of(), List.of("root#L", "root#R"), Map.of());
		var root = roundTrip(saved, CURRENT_WRITER_REFERENCED_CHILDREN_F3E75AF2);
		assertThat(root.getEvent()).isNull();
		assertThat(root.getEventHeaders()).isNull();
		assertThat(root.getHistoryStates()).isEmpty();
		assertThat(root.getChilds()).isEmpty();
		assertThat(root.getChildReferences()).containsExactly("root#L", "root#R");
	}

	@Test
	void twoInlineChildrenFollowedByParentFields() throws Exception {
		var saved = twoChildContext();
		var root = roundTrip(saved, CURRENT_WRITER_TWO_INLINE_CHILDREN_A7788FB8);
		assertTwoChildContext(root);
	}

	@Test
	void reconstructedV1TwoInlineChildrenPreservesFieldsUnderV1Reader() {
		// Verifies the reconstructed V1 fixture bytes are reproducible and valid under
		// the 7-field V1 reader. Decoding these same bytes with the current reader is
		// the isolated #18 failing replay; this test does not assert that exception.
		var saved = twoChildContext();
		var bytes = Base64.getDecoder().decode(RECONSTRUCTED_V1_TWO_INLINE_CHILDREN);
		var original = bytes.clone();
		assertThat(encodeReconstructedV1WithProductionRegistrations(saved)).containsExactly(bytes);

		var root = decodeReconstructedV1WithProductionRegistrations(bytes);
		assertThat(bytes).containsExactly(original);
		assertThat(decodeReconstructedV1WithProductionRegistrations(bytes)).isEqualTo(root);
		assertTwoChildContext(root);
	}

	private StateMachineContext<String, String> roundTrip(StateMachineContext<String, String> saved,
			String fixture) throws Exception {
		var bytes = Base64.getDecoder().decode(fixture);
		var original = bytes.clone();
		assertThat(codec.serialiseStateMachineContext(saved)).containsExactly(bytes);
		var root = codec.deserialiseStateMachineContext(bytes);
		assertThat(bytes).containsExactly(original);
		assertThat(codec.deserialiseStateMachineContext(bytes)).isEqualTo(root);
		assertThat(root.getId()).isEqualTo("root");
		assertThat(root.getState()).isEqualTo("S2");
		return root;
	}

	private static StateMachineContext<String, String> twoChildContext() {
		var left = context("root#L", "S22", "open-left", List.of(), List.of(), Map.of("H2", "S22"));
		var right = context("root#R", "S31", "open-right", List.of(), List.of(), Map.of("H3", "S31"));
		return context("root", "S2", "switch", List.of(left, right), List.of(), Map.of("S2", "S22"));
	}

	private static void assertTwoChildContext(StateMachineContext<String, String> root) {
		assertThat(root.getId()).isEqualTo("root");
		assertThat(root.getState()).isEqualTo("S2");
		assertThat(root.getEvent()).isEqualTo("switch");
		assertThat(root.getEventHeaders()).isNull();
		assertThat(root.getHistoryStates()).containsExactlyEntriesOf(Map.of("S2", "S22"));
		assertThat(root.getChildReferences()).isEmpty();
		assertThat(root.getChilds()).hasSize(2);
		assertThat(root.getChilds().get(0)).isNotEqualTo(root.getChilds().get(1));
		assertThat(root.getChilds().get(0)).satisfies(c -> {
			assertThat(c.getId()).isEqualTo("root#L");
			assertThat(c.getState()).isEqualTo("S22");
			assertThat(c.getEvent()).isEqualTo("open-left");
			assertThat(c.getHistoryStates()).containsExactlyEntriesOf(Map.of("H2", "S22"));
			assertThat(c.getChildReferences()).isEmpty();
			assertThat(c.getChilds()).isEmpty();
		});
		assertThat(root.getChilds().get(1)).satisfies(c -> {
			assertThat(c.getId()).isEqualTo("root#R");
			assertThat(c.getState()).isEqualTo("S31");
			assertThat(c.getEvent()).isEqualTo("open-right");
			assertThat(c.getHistoryStates()).containsExactlyEntriesOf(Map.of("H3", "S31"));
			assertThat(c.getChildReferences()).isEmpty();
			assertThat(c.getChilds()).isEmpty();
		});
	}

	private static Kryo reconstructedV1KryoWithProductionRegistrations() {
		Kryo kryo = new Kryo();
		KryoStateMachineSerialisationDefaults.registerDefaults(kryo);
		var v1 = new ReconstructedV1Serializer<String, String>();
		kryo.getRegistration(StateMachineContext.class).setSerializer(v1);
		kryo.getRegistration(DefaultStateMachineContext.class).setSerializer(v1);
		return kryo;
	}

	private static byte[] encodeReconstructedV1WithProductionRegistrations(
			StateMachineContext<String, String> context) {
		Kryo kryo = reconstructedV1KryoWithProductionRegistrations();
		ByteArrayOutputStream bos = new ByteArrayOutputStream();
		try (Output output = new Output(bos)) {
			kryo.writeObject(output, context);
		}
		return bos.toByteArray();
	}

	@SuppressWarnings("unchecked")
	private static StateMachineContext<String, String> decodeReconstructedV1WithProductionRegistrations(byte[] bytes) {
		Kryo kryo = reconstructedV1KryoWithProductionRegistrations();
		try (Input input = new Input(bytes)) {
			return kryo.readObject(input, StateMachineContext.class);
		}
	}

	private static StateMachineContext<String, String> context(String id, String state, String event,
			List<StateMachineContext<String, String>> children, List<String> refs, Map<String, String> history) {
		return new DefaultStateMachineContext<>(new ArrayList<>(refs), new ArrayList<>(children),
				state, event, null, null, new HashMap<>(history), id);
	}

	private static class ReconstructedV1Serializer<S, E> extends Serializer<StateMachineContext<S, E>> {

		@Override
		public void write(Kryo kryo, Output output, StateMachineContext<S, E> context) {
			kryo.writeClassAndObject(output, context.getEvent());
			kryo.writeClassAndObject(output, context.getState());
			kryo.writeClassAndObject(output, context.getEventHeaders());
			kryo.writeClassAndObject(output,
					context.getExtendedState() != null ? context.getExtendedState().getVariables() : null);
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
			return new DefaultStateMachineContext<>(childs, state, event, eventHeaders,
					new DefaultExtendedState(variables), historyStates, id);
		}
	}
}
