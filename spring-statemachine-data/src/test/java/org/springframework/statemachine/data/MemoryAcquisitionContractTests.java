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
package org.springframework.statemachine.data;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.springframework.statemachine.StateMachineContext;
import org.springframework.statemachine.persist.AbstractPersistingStateMachineInterceptor;
import org.springframework.statemachine.persist.StateMachineRuntimePersister;
import org.springframework.statemachine.support.StateMachineInterceptor;

class MemoryAcquisitionContractTests extends AcquisitionContract {

	private final Map<String, StateMachineContext<String, String>> records = new HashMap<>();

	@Override
	protected StateMachineRuntimePersister<String, String, String> openStore() {
		return new Store();
	}

	@Override
	protected void closeStore() {
		records.clear();
	}

	@Override
	protected List<String> actualStoredKeys() {
		return new TreeSet<>(records.keySet()).stream()
				.map(key -> {
					var ctx = records.get(key);
					return "memory:" + key + "(machineId=" + ctx.getId() + ",state=" + ctx.getState() + ")";
				})
				.toList();
	}

	private class Store extends AbstractPersistingStateMachineInterceptor<String, String, String>
			implements StateMachineRuntimePersister<String, String, String> {

		@Override
		public void write(StateMachineContext<String, String> context, String key) {
			recordWrite(key, context.getState());
			records.put(key, context);
		}

		@Override
		public StateMachineContext<String, String> read(String key) {
			return records.get(key);
		}

		@Override
		public StateMachineInterceptor<String, String> getInterceptor() {
			return this;
		}
	}
}
