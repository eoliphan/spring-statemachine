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
package org.springframework.statemachine.data.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.statemachine.StateMachineContext;
import org.springframework.statemachine.kryo.KryoStateMachineSerialisationService;
import org.springframework.statemachine.support.DefaultExtendedState;
import org.springframework.statemachine.support.DefaultStateMachineContext;

/**
 * Tests which row a write uses, including rows from versions that always used the machine id as key (#101).
 */
class JpaRepositoryStateMachinePersistTests {

	private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
			JpaRepositoryTests.TestConfig.class);

	private final JpaStateMachineRepository repository = context.getBean(JpaStateMachineRepository.class);

	private final JpaRepositoryStateMachinePersist<String, String> persist = new JpaRepositoryStateMachinePersist<>(
			repository);

	private final String machineId = "machine-" + UUID.randomUUID();

	private final String key = UUID.randomUUID().toString();

	@AfterEach
	void deleteRows() {
		try (context) {
			repository.deleteAllById(List.of(machineId, key));
		}
	}

	@Test
	void eachKeyReadsBackItsOwnRecord() throws Exception {
		persist.write(snapshot("S2", "S22"), machineId);
		persist.write(snapshot("S1", "S11"), key);

		assertRecord(machineId, "S2", "S22");
		assertRecord(key, "S1", "S11");
	}

	@Test
	void firstWriteUnderAKeyThatIsNotAStringLeavesTheMachineIdUnused() throws Exception {
		UUID uuid = UUID.fromString(key);
		persist.write(snapshot("S1", "S11"), uuid);

		assertThat(persist.read(uuid)).isNotNull();
		assertRecord(key, "S1", "S11");
		assertThat(repository.findById(machineId)).isEmpty();
	}

	@Test
	void earlierRowUnderTheMachineIdRestoresAndUpdatesInPlace() throws Exception {
		saveAsEarlierVersion(snapshot("S1", "S11"));
		assertRecord(machineId, "S1", "S11");

		long rows = repository.count();
		persist.write(snapshot("S2", "S22"), machineId);
		assertThat(repository.count()).isEqualTo(rows);
		assertRecord(machineId, "S2", "S22");
	}

	@Test
	void earlierRowForADifferentKeyStaysUnderTheMachineId() throws Exception {
		saveAsEarlierVersion(snapshot("S1", "S11"));
		assertThat(persist.read(key)).isNull();

		persist.write(snapshot("S2", "S22"), key);
		assertRecord(key, "S2", "S22");
		assertRecord(machineId, "S1", "S11");
	}

	@Test
	void writeWithoutAKeyUsesTheMachineId() throws Exception {
		persist.write(snapshot("S1", "S11"), null);
		assertRecord(machineId, "S1", "S11");
	}

	private void saveAsEarlierVersion(StateMachineContext<String, String> snapshot) throws Exception {
		JpaRepositoryStateMachine row = new JpaRepositoryStateMachine();
		row.setMachineId(snapshot.getId());
		row.setState(snapshot.getState());
		row.setStateMachineContext(
				new KryoStateMachineSerialisationService<String, String>().serialiseStateMachineContext(snapshot));
		repository.save(row);
	}

	/** The state, its history and its variable differ between records, so a mixed record cannot pass. */
	private StateMachineContext<String, String> snapshot(String state, String history) {
		DefaultExtendedState variables = new DefaultExtendedState();
		variables.getVariables().put("saved", state);
		return new DefaultStateMachineContext<>(state, null, null, variables, new HashMap<>(Map.of("S2", history)), machineId);
	}

	private void assertRecord(String storedKey, String state, String history) throws Exception {
		assertThat(repository.findById(storedKey)).get().extracting(JpaRepositoryStateMachine::getState).isEqualTo(state);
		StateMachineContext<String, String> read = persist.read(storedKey);
		assertThat(read.getId()).isEqualTo(machineId);
		assertThat(read.getState()).isEqualTo(state);
		assertThat(read.getHistoryStates()).isEqualTo(Map.of("S2", history));
		assertThat(read.getExtendedState().getVariables())
				.containsExactlyInAnyOrderEntriesOf(Map.of("saved", state));
	}
}
