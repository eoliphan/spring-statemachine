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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.statemachine.StateMachineContext;
import org.springframework.statemachine.support.DefaultExtendedState;
import org.springframework.statemachine.support.DefaultStateMachineContext;

/**
 * Tests for {@link KryoStateMachineSerialisationService}.
 *
 * @author Janne Valkealahti
 *
 */
public class KryoStateMachineSerialisationServiceTests {

	@Test
	public void testAnonymousContextWithChilds() throws Exception {
		// Contexts without ids: siblings must not be merged and a parent id is optional.
		StateMachineContext<String, String> child1 = new DefaultStateMachineContext<String, String>("child1", null, null,
				new DefaultExtendedState());
		StateMachineContext<String, String> child2 = new DefaultStateMachineContext<String, String>("child2", null, null,
				new DefaultExtendedState());
		List<StateMachineContext<String, String>> childs = new ArrayList<>();
		childs.add(child1);
		childs.add(child2);
		StateMachineContext<String, String> root = new DefaultStateMachineContext<String, String>(childs, "root", null,
				null, new DefaultExtendedState());

		KryoStateMachineSerialisationService<String, String> service = new KryoStateMachineSerialisationService<>();
		byte[] bytes = service.serialiseStateMachineContext(root);

		StateMachineContext<String, String> context = service.deserialiseStateMachineContext(bytes);
		assertThat(context.getChilds()).hasSize(2);
	}

	@Test
	public void testContextWithChilds() throws Exception {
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
		StateMachineContext<String, String> child3 = new DefaultStateMachineContext<>("child3", null, null,
				new DefaultExtendedState());
		List<StateMachineContext<String, String>> childs = new ArrayList<>();
		childs.add(child1);
		childs.add(child2);
		childs.add(child3);
		StateMachineContext<String, String> root = new DefaultStateMachineContext<>(
				new ArrayList<>(List.of("root-ref")), childs, "root", "root-event",
				new HashMap<>(Map.of("rootHeader", "rootValue")),
				new DefaultExtendedState(new HashMap<>(Map.of("rootKey", "rootVar"))),
				new HashMap<>(Map.of("S2", "S22")), "root-id");

		KryoStateMachineSerialisationService<String, String> service = new KryoStateMachineSerialisationService<>();
		byte[] bytes = service.serialiseStateMachineContext(root);
		byte[] original = bytes.clone();

		StateMachineContext<String, String> context = service.deserialiseStateMachineContext(bytes);
		assertThat(bytes).containsExactly(original);
		assertThat(context).isEqualTo(root);
		assertThat(context.getId()).isEqualTo("root-id");
		assertThat(context.getState()).isEqualTo("root");
		assertThat(context.getEvent()).isEqualTo("root-event");
		assertThat(context.getEventHeaders()).containsExactlyEntriesOf(Map.of("rootHeader", "rootValue"));
		assertThat(context.getExtendedState().getVariables()).containsExactlyEntriesOf(Map.of("rootKey", "rootVar"));
		assertThat(context.getHistoryStates()).containsExactlyEntriesOf(Map.of("S2", "S22"));
		assertThat(context.getChildReferences()).containsExactly("root-ref");
		assertThat(context.getChilds()).hasSize(3);
		assertThat(context.getChilds().get(0)).isNotEqualTo(context.getChilds().get(1));

		assertThat(context.getChilds().get(0)).satisfies(c -> {
			assertThat(c.getId()).isEqualTo("child-id-1");
			assertThat(c.getState()).isEqualTo("child1");
			assertThat(c.getEvent()).isEqualTo("event1");
			assertThat(c.getEventHeaders()).containsExactlyEntriesOf(Map.of("h1", "v1"));
			assertThat(c.getExtendedState().getVariables()).containsExactlyEntriesOf(Map.of("k1", "val1"));
			assertThat(c.getHistoryStates()).containsExactlyEntriesOf(Map.of("H1", "S11"));
			assertThat(c.getChildReferences()).containsExactly("ref-1");
			assertThat(c.getChilds()).isEmpty();
		});
		assertThat(context.getChilds().get(1)).satisfies(c -> {
			assertThat(c.getId()).isEqualTo("child-id-2");
			assertThat(c.getState()).isEqualTo("child2");
			assertThat(c.getEvent()).isEqualTo("event2");
			assertThat(c.getEventHeaders()).containsExactlyEntriesOf(Map.of("h2", "v2"));
			assertThat(c.getExtendedState().getVariables()).containsExactlyEntriesOf(Map.of("k2", "val2"));
			assertThat(c.getHistoryStates()).containsExactlyEntriesOf(Map.of("H2", "S22"));
			assertThat(c.getChildReferences()).containsExactly("ref-2");
			assertThat(c.getChilds()).isEmpty();
		});
		assertThat(context.getChilds().get(2)).satisfies(c -> {
			assertThat(c.getState()).isEqualTo("child3");
			assertThat(c.getExtendedState().getVariables()).isEmpty();
			assertThat(c.getChilds()).isEmpty();
		});
	}
}
