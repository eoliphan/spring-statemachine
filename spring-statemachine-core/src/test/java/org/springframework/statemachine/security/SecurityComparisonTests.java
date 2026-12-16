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
package org.springframework.statemachine.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.messaging.support.GenericMessage;
import org.springframework.security.access.AccessDecisionManager;
import org.springframework.security.access.vote.AffirmativeBased;
import org.springframework.security.access.vote.RoleVoter;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.statemachine.security.SecurityRule.ComparisonType;

import reactor.core.publisher.Mono;

class SecurityComparisonTests {

	private enum Scope {
		EVENT, GLOBAL_TRANSITION, INDIVIDUAL_TRANSITION
	}

	@TestFactory
	List<DynamicTest> compareAllThreeVotes() {
		List<DynamicTest> tests = new ArrayList<>();
		for (Scope scope : Scope.values()) {
			for (ComparisonType mode : ComparisonType.values()) {
				for (int mask = 0; mask < 8; mask++) {
					boolean role = (mask & 1) != 0;
					boolean object = (mask & 2) != 0;
					boolean expression = (mask & 4) != 0;
					int grants = Integer.bitCount(mask);
					boolean allowed = switch (mode) {
						case ANY -> grants >= 1;
						case MAJORITY -> grants >= 2;
						case ALL -> grants == 3;
					};
					String name = scope + " " + mode + " role=" + role + " object=" + object + " expression=" + expression;
					tests.add(dynamicTest(name, () ->
							assertDecision(scope, mode, role, object, expression, null, allowed)));
				}
			}
		}
		return tests;
	}

	@Test
	void nullModeRetainsAnyDefault() throws Exception {
		for (Scope scope : Scope.values()) {
			assertDecision(scope, null, true, false, false, null, true);
			assertDecision(scope, null, false, false, false, null, false);
		}
	}

	@Test
	void customManagerDecidesOnRoleAlone() throws Exception {
		var manager = new AffirmativeBased(List.of(new RoleVoter()));
		for (Scope scope : Scope.values()) {
			assertDecision(scope, ComparisonType.ALL, true, false, false, manager, true);
			assertDecision(scope, ComparisonType.ANY, false, true, true, manager, false);
		}
	}

	private void assertDecision(Scope scope, ComparisonType mode, boolean role, boolean object, boolean expression,
			AccessDecisionManager manager, boolean allowed) throws Exception {
		var builder = StateMachineBuilder.<String, String>builder();
		var security = builder.configureConfiguration().withSecurity();
		builder.configureStates().withStates().initial("S0").state("S1");
		var transition = builder.configureTransitions().withExternal().source("S0").target("S1").event("A");
		String attributes = role ? "ROLE_USER," : "ROLE_ADMIN,";
		attributes += scope == Scope.EVENT ? (object ? "EVENT_A" : "EVENT_B")
				: (object ? "TRANSITION_TARGET_S1" : "TRANSITION_TARGET_S2");
		String rule = Boolean.toString(expression);
		switch (scope) {
			case EVENT -> security.event(attributes, mode).event(rule).eventAccessDecisionManager(manager);
			case GLOBAL_TRANSITION -> security.transition(attributes, mode).transition(rule)
					.transitionAccessDecisionManager(manager);
			case INDIVIDUAL_TRANSITION -> {
				security.transitionAccessDecisionManager(manager);
				transition.secured(attributes, mode).secured(rule);
			}
		}

		var machine = builder.build();
		SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("user", "password", "ROLE_USER"));
		try {
			machine.startReactively().block();
			machine.sendEvent(Mono.just(new GenericMessage<>("A"))).blockLast();
			assertThat(machine.getState().getId()).as("%s %s", scope, mode).isEqualTo(allowed ? "S1" : "S0");
		} finally {
			SecurityContextHolder.clearContext();
			machine.stopReactively().block();
		}
	}
}
