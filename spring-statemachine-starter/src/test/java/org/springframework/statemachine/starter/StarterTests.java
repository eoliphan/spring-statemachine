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
package org.springframework.statemachine.starter;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.config.EnableStateMachineFactory;
import org.springframework.statemachine.config.StateMachineConfigurerAdapter;
import org.springframework.statemachine.config.StateMachineFactory;
import org.springframework.statemachine.config.builders.StateMachineStateConfigurer;
import org.springframework.statemachine.config.builders.StateMachineTransitionConfigurer;

import reactor.core.publisher.Mono;

class StarterTests {

	@Test
	@SuppressWarnings("unchecked")
	void runsMachineWithOnlyStarterDependencies() {
		try (var context = new SpringApplicationBuilder(Application.class).web(WebApplicationType.NONE).run()) {
			StateMachineFactory<String, String> factory = context.getBean(StateMachineFactory.class);
			var machine = factory.getStateMachine();
			machine.startReactively().block();
			try {
				machine.sendEvent(Mono.just(MessageBuilder.withPayload("go").build())).blockLast();
				assertEquals("running", machine.getState().getId());
			} finally {
				machine.stopReactively().block();
			}
		}
	}

	@Configuration
	@EnableAutoConfiguration
	@EnableStateMachineFactory
	static class Application extends StateMachineConfigurerAdapter<String, String> {

		@Override
		public void configure(StateMachineStateConfigurer<String, String> states) throws Exception {
			states.withStates().initial("ready").state("running");
		}

		@Override
		public void configure(StateMachineTransitionConfigurer<String, String> transitions) throws Exception {
			transitions.withExternal().source("ready").target("running").event("go");
		}
	}
}
