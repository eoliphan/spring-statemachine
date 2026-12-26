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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.statemachine.StateMachineContext;
import org.springframework.statemachine.data.AcquisitionContract;
import org.springframework.statemachine.persist.StateMachineRuntimePersister;

class JpaAcquisitionContractTests extends AcquisitionContract {

	private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();

	@Override
	protected StateMachineRuntimePersister<String, String, String> openStore() {
		context.register(JpaRepositoryTests.TestConfig.class);
		context.refresh();
		return new JpaPersistingStateMachineInterceptor<String, String, String>(
				context.getBean(JpaStateMachineRepository.class)) {
			@Override
			public void write(StateMachineContext<String, String> snapshot, String key) throws Exception {
				recordWrite(key, snapshot.getState());
				super.write(snapshot, key);
			}
		};
	}

	@Override
	protected void closeStore() {
		try (context) {
			if (context.isActive()) {
				context.getBean(JpaStateMachineRepository.class).deleteAllById(java.util.List.of(id, other));
			}
		}
	}

	@Override
	protected List<String> actualStoredKeys() {
		var entities = new ArrayList<JpaRepositoryStateMachine>();
		context.getBean(JpaStateMachineRepository.class).findAllById(List.of(id, other)).forEach(entities::add);
		entities.sort(Comparator.comparing(JpaRepositoryStateMachine::getMachineId));
		return entities.stream()
				.map(e -> "state_machine.machine_id=" + e.getMachineId() + "(state=" + e.getState() + ")")
				.toList();
	}

	@Override
	protected boolean honorsDistinctContextKey() {
		// JpaRepositoryStateMachinePersist.build ignores contextObj and keys by context.getId();
		// strict distinct-key isolation for JPA is verified in isolated Replay 6 (#54).
		return false;
	}
}
