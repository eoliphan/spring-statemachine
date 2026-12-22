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

import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.statemachine.StateMachineContext;
import org.springframework.statemachine.support.DefaultStateMachineContext;

class LegacyContextFixtureTests {

	private final KryoStateMachineSerialisationService<String, String> codec =
			new KryoStateMachineSerialisationService<>();

	@Test
	void inlineChildFollowedByParentFields() throws Exception {
		var child = context("root#L", "S22", List.of(), List.of(), Map.of());
		var saved = context("root", "S2", List.of(child), List.of(), Map.of("S2", "S22"));
		var root = roundTrip(saved, "AQADAVOyAAAUAQENAQADAVMysgAAFAEAEAEAAwFyb290I8wUAQAQAQEDAwMGAwFyb2/0FAEA");
		assertThat(root.getHistoryStates()).containsExactlyEntriesOf(Map.of("S2", "S22"));
		assertThat(root.getChildReferences()).isEmpty();
		assertThat(root.getChilds()).singleElement().satisfies(c -> {
			assertThat(c.getId()).isEqualTo("root#L");
			assertThat(c.getState()).isEqualTo("S22");
			assertThat(c.getHistoryStates()).isEmpty();
			assertThat(c.getChildReferences()).isEmpty();
			assertThat(c.getChilds()).isEmpty();
		});
	}

	@Test
	void referencedChildren() throws Exception {
		var saved = context("root", "S2", List.of(), List.of("root#L", "root#R"), Map.of());
		var root = roundTrip(saved, "AQADAVOyAAAUAQAQAQADAXJvb/QUAQIDAXJvb3QjzAMBcm9vdCPS");
		assertThat(root.getHistoryStates()).isEmpty();
		assertThat(root.getChilds()).isEmpty();
		assertThat(root.getChildReferences()).containsExactly("root#L", "root#R");
	}

	private StateMachineContext<String, String> roundTrip(StateMachineContext<String, String> saved,
			String fixture) throws Exception {
		// Frozen with the production registrations at f3e75af2. Always read the original bytes.
		var bytes = Base64.getDecoder().decode(fixture);
		assertThat(codec.serialiseStateMachineContext(saved)).containsExactly(bytes);
		var root = codec.deserialiseStateMachineContext(bytes);
		assertThat(root.getId()).isEqualTo("root");
		assertThat(root.getState()).isEqualTo("S2");
		return root;
	}

	private static StateMachineContext<String, String> context(String id, String state,
			List<StateMachineContext<String, String>> children, List<String> refs, Map<String, String> history) {
		return new DefaultStateMachineContext<>(new ArrayList<>(refs), new ArrayList<>(children),
				state, null, null, null, new HashMap<>(history), id);
	}
}
