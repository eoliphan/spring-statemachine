/*
 * Copyright 2015-2023 the original author or authors.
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import org.aopalliance.intercept.MethodInterceptor;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.aop.Advisor;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.NameMatchMethodPointcut;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.core.Ordered;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.statemachine.StateContext;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.StateMachineEventResult;
import org.springframework.statemachine.StateMachineEventResult.ResultType;
import org.springframework.statemachine.action.Action;
import org.springframework.statemachine.config.EnableStateMachine;
import org.springframework.statemachine.config.EnumStateMachineConfigurerAdapter;
import org.springframework.statemachine.config.builders.StateMachineConfigurationConfigurer;
import org.springframework.statemachine.config.builders.StateMachineStateConfigurer;
import org.springframework.statemachine.config.builders.StateMachineTransitionConfigurer;
import org.springframework.statemachine.security.ActionSecurityTests.Config1;
import org.springframework.statemachine.security.ActionSecurityTests.Config2;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.annotation.DirtiesContext.ClassMode;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import reactor.core.publisher.Mono;
import reactor.core.publisher.Signal;

/**
 * Tests for securing actions.
 *
 * @author Janne Valkealahti
 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = {Config1.class, Config2.class})
@DirtiesContext(classMode = ClassMode.BEFORE_EACH_TEST_METHOD)
public class ActionSecurityTests {

	private static final Duration TIMEOUT = Duration.ofSeconds(5);
	@Autowired StateMachine<States, Events> machine;
	@Autowired Action<States, Events> securedAction;
	@Autowired ActionAudit audit;

	@AfterEach
	void tearDown() {
		try {
			machine.stopReactively().block(TIMEOUT);
		} finally {
			SecurityContextHolder.clearContext();
		}
	}

	@Test
	void actionBeanIsProtected() {
		Thread testThread = Thread.currentThread();
		runAs(auth("control-foo", "ROLE_FOO"), () -> {
			assertThatThrownBy(() -> securedAction.execute(null)).isInstanceOf(AccessDeniedException.class);
			return null;
		});
		assertThat(audit.effects).isEmpty();
		runAs(auth("control-user", "ROLE_USER"), () -> { securedAction.execute(null); return null; });
		assertThat(audit.effects).containsExactly(new Call("control-user", testThread));
	}

	@Test
	void authorizedThenUnauthorized() {
		assertCallerOrder(auth("startup-foo", "ROLE_FOO"), auth("caller-user", "ROLE_USER"), true,
				auth("caller-foo", "ROLE_FOO"), false);
	}

	@Test
	void unauthorizedThenAuthorized() {
		assertCallerOrder(auth("startup-user", "ROLE_USER"), auth("caller-foo", "ROLE_FOO"), false,
				auth("caller-user", "ROLE_USER"), true);
	}

	private void assertCallerOrder(Authentication startup, Authentication first, boolean firstAllowed,
			Authentication second, boolean secondAllowed) {
		Thread testThread = Thread.currentThread();
		runAs(startup, () -> machine.startReactively().doOnSuccess(v -> audit.trace.add("start:complete"))
				.contextWrite(ReactiveSecurityContextHolder.withAuthentication(startup)).block(TIMEOUT));
		assertThat(machine.getState().getIds()).containsOnly(States.S0);
		assertThat(audit.attempts).isEmpty();
		assertThat(audit.effects).isEmpty();

		Observation firstObs = send("A1", Events.A, first);
		assertSend("A1", firstObs, firstAllowed, first.getName(), testThread);

		Observation resetObs = send("B", Events.B, startup);
		assertThat(resetObs.terminal != null && resetObs.terminal.isOnComplete()).isTrue();
		assertThat(resetObs.attempts).isEmpty();
		assertThat(resetObs.effects).isEmpty();
		assertThat(resetObs.destination).containsOnly(States.S0);

		Observation secondObs = send("A2", Events.A, second);
		assertSend("A2", secondObs, secondAllowed, second.getName(), testThread);

		assertThat(List.of(firstObs.effects.size(), secondObs.effects.size()))
				.containsExactly(firstAllowed ? 1 : 0, secondAllowed ? 1 : 0);
		assertThat(audit.trace).containsExactly("start:complete",
				"A1:subscribe", "proxy:attempt", firstAllowed ? "proxy:returned" : "proxy:threw",
				firstAllowed ? "A1:complete" : "A1:error", "B:subscribe", "B:complete",
				"A2:subscribe", "proxy:attempt", secondAllowed ? "proxy:returned" : "proxy:threw",
				secondAllowed ? "A2:complete" : "A2:error");
	}

	private Observation send(String label, Events event, Authentication auth) {
		return runAs(auth, () -> {
			int a0 = audit.attempts.size(), e0 = audit.effects.size(), d0 = audit.denials.size();
			List<StateMachineEventResult<States, Events>> results = machine
					.sendEvent(Mono.just(MessageBuilder.withPayload(event).build()))
					.doOnSubscribe(s -> audit.trace.add(label + ":subscribe"))
					.contextWrite(ReactiveSecurityContextHolder.withAuthentication(auth))
					.collectList().block(TIMEOUT);
			assertThat(results).hasSize(1);
			StateMachineEventResult<States, Events> result = results.get(0);
			assertThat(result.getMessage().getPayload()).isEqualTo(event);
			assertThat(result.getResultType()).isEqualTo(ResultType.ACCEPTED);
			Signal<Void> terminal = result.complete()
					.doOnSuccess(v -> audit.trace.add(label + ":complete"))
					.doOnError(e -> audit.trace.add(label + ":error"))
					.contextWrite(ReactiveSecurityContextHolder.withAuthentication(auth))
					.materialize().block(TIMEOUT);
			List<States> dest = machine.getState() == null ? List.of() : List.copyOf(machine.getState().getIds());
			return new Observation(terminal, List.copyOf(audit.attempts.subList(a0, audit.attempts.size())),
					List.copyOf(audit.effects.subList(e0, audit.effects.size())),
					List.copyOf(audit.denials.subList(d0, audit.denials.size())), dest);
		});
	}

	private void assertSend(String label, Observation obs, boolean allowed, String principal, Thread testThread) {
		if (!allowed) {
			Throwable err = obs.terminal != null ? obs.terminal.getThrowable() : null;
			System.out.println("OBSERVED denied " + label + " destination="
					+ (obs.destination.isEmpty() ? "<none>" : obs.destination)
					+ " terminal=" + obs.terminal + " cause=" + (err != null ? err.getCause() : null));
		}
		SoftAssertions.assertSoftly(softly -> {
			softly.assertThat(obs.attempts).as("%s proxy attempts", label)
					.containsExactly(new Call(principal, testThread));
			if (allowed) {
				softly.assertThat(obs.effects).as("%s authorized effects", label)
						.containsExactly(new Call(principal, testThread));
				softly.assertThat(obs.terminal != null && obs.terminal.isOnComplete())
						.as("%s authorized complete() terminal=%s", label, obs.terminal).isTrue();
				softly.assertThat(obs.destination).as("%s authorized destination", label).containsOnly(States.S1);
			} else {
				softly.assertThat(obs.effects).as("%s unauthorized effects", label).isEmpty();
				softly.assertThat(obs.terminal != null && obs.terminal.isOnError())
						.as("%s denied complete() terminal=%s", label, obs.terminal).isTrue();
				softly.assertThat(obs.denials).as("%s denials from the proxy", label).hasSize(1)
						.allSatisfy(denial -> assertThat(denial).isInstanceOf(AccessDeniedException.class));
				softly.assertThat(obs.denials).as("%s denial in the causes of terminal=%s", label, obs.terminal)
						.allMatch(denial -> hasCause(obs.terminal != null ? obs.terminal.getThrowable() : null, denial));
			}
		});
	}

	private static Authentication auth(String principal, String role) {
		return new TestingAuthenticationToken(principal, "password", role);
	}

	private static <T> T runAs(Authentication auth, Supplier<T> work) {
		SecurityContext previous = SecurityContextHolder.getContext();
		try {
			SecurityContext ctx = SecurityContextHolder.createEmptyContext();
			ctx.setAuthentication(auth);
			SecurityContextHolder.setContext(ctx);
			return work.get();
		} finally { SecurityContextHolder.setContext(previous); }
	}

	private static String currentPrincipal() {
		Authentication auth = SecurityContextHolder.getContext().getAuthentication();
		return auth != null ? auth.getName() : "<none>";
	}

	private static boolean hasCause(Throwable error, Throwable expected) {
		for (Throwable cur = error; cur != null; cur = cur.getCause()) {
			if (cur == expected) return true;
			if (cur.getCause() == cur) break;
		}
		return false;
	}

	@Configuration
	@EnableMethodSecurity(securedEnabled = true)
	public static class Config1 {
		@Bean static ActionAudit actionAudit() { return new ActionAudit(); }
		@Bean Action<States, Events> securedAction(ActionAudit audit) { return new SecuredAction(audit); }

		// Runs before the security check, on the same proxy, so it also sees denied calls. The machine gets the
		// secured bean itself. A wrapper around the bean would hide a machine that bypasses the proxy.
		@Bean
		@Role(BeanDefinition.ROLE_INFRASTRUCTURE)
		static Advisor attemptRecorder(ActionAudit audit) {
			var pointcut = new NameMatchMethodPointcut();
			pointcut.setClassFilter(SecuredAction.class::isAssignableFrom);
			pointcut.setMappedName("execute");
			MethodInterceptor recorder = invocation -> {
				audit.attempts.add(new Call(currentPrincipal(), Thread.currentThread()));
				audit.trace.add("proxy:attempt");
				try {
					Object result = invocation.proceed();
					audit.trace.add("proxy:returned");
					return result;
				} catch (RuntimeException ex) {
					audit.denials.add(ex);
					audit.trace.add("proxy:threw");
					throw ex;
				}
			};
			var advisor = new DefaultPointcutAdvisor(pointcut, recorder);
			advisor.setOrder(Ordered.HIGHEST_PRECEDENCE);
			return advisor;
		}
	}

	@Configuration
	@EnableStateMachine
	public static class Config2 extends EnumStateMachineConfigurerAdapter<States, Events> {
		@Autowired Action<States, Events> securedAction;

		@Override
		public void configure(StateMachineConfigurationConfigurer<States, Events> config) throws Exception {
			config.withConfiguration().autoStartup(false).and().withSecurity().enabled(true);
		}

		@Override
		public void configure(StateMachineStateConfigurer<States, Events> states) throws Exception {
			states.withStates().initial(States.S0).state(States.S0).state(States.S1, securedAction, null);
		}

		@Override
		public void configure(StateMachineTransitionConfigurer<States, Events> transitions) throws Exception {
			transitions.withExternal().source(States.S0).target(States.S1).event(Events.A)
					.and().withExternal().source(States.S1).target(States.S0).event(Events.B)
					.and().withInternal().source(States.S0).event(Events.B);
		}
	}

	public enum States { S0, S1 }
	public enum Events { A, B }
	record Call(String principal, Thread thread) {}
	record Observation(Signal<Void> terminal, List<Call> attempts, List<Call> effects, List<Throwable> denials,
			List<States> destination) {}

	static class ActionAudit {
		final List<Call> attempts = new CopyOnWriteArrayList<>();
		final List<Call> effects = new CopyOnWriteArrayList<>();
		final List<Throwable> denials = new CopyOnWriteArrayList<>();
		final List<String> trace = new CopyOnWriteArrayList<>();
	}

	static class SecuredAction implements Action<States, Events> {
		private final ActionAudit audit;
		SecuredAction(ActionAudit audit) { this.audit = audit; }

		@Secured("ROLE_USER")
		@Override
		public void execute(StateContext<States, Events> context) {
			audit.effects.add(new Call(currentPrincipal(), Thread.currentThread()));
		}
	}
}
