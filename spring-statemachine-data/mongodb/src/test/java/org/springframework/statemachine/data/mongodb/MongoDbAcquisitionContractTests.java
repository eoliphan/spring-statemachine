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
package org.springframework.statemachine.data.mongodb;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.junit.jupiter.api.Tag;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.statemachine.StateMachineContext;
import org.springframework.statemachine.data.AcquisitionContract;
import org.springframework.statemachine.persist.StateMachineRuntimePersister;

@EnabledOnMongoDb
@Tag("mongodb")
class MongoDbAcquisitionContractTests extends AcquisitionContract {

	private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();

	@Override
	protected StateMachineRuntimePersister<String, String, String> openStore() {
		context.register(MongoDbRepositoryTests.TestConfig.class);
		context.refresh();
		return new MongoDbPersistingStateMachineInterceptor<String, String, String>(
				context.getBean(MongoDbStateMachineRepository.class)) {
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
				context.getBean(MongoDbStateMachineRepository.class).deleteAllById(java.util.List.of(id, other));
			}
		}
	}

	@Override
	protected List<String> actualStoredKeys() {
		var entities = new ArrayList<MongoDbRepositoryStateMachine>();
		context.getBean(MongoDbStateMachineRepository.class).findAllById(List.of(id, other)).forEach(entities::add);
		entities.sort(Comparator.comparing(MongoDbRepositoryStateMachine::getId));
		return entities.stream()
				.map(e -> "MongoDbRepositoryStateMachine._id=" + e.getId()
						+ "(machineId=" + e.getMachineId() + ",state=" + e.getState() + ")")
				.toList();
	}
}
