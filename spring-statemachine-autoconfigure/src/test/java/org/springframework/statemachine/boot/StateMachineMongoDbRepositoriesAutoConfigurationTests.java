/*
 * Copyright 2016-2020 the original author or authors.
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
package org.springframework.statemachine.boot;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration;
import org.springframework.boot.data.mongodb.autoconfigure.DataMongoRepositoriesAutoConfiguration;
import org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.statemachine.boot.autoconfigure.StateMachineMongoDbRepositoriesAutoConfiguration;

public class StateMachineMongoDbRepositoriesAutoConfigurationTests {

	private AnnotationConfigApplicationContext context;

	@AfterEach
	public void close() {
		if (context != null) {
			context.close();
		}
		context = null;
	}

	@Test
	public void testMongoEnabled() throws Exception {
		load();
		assertThat(context.containsBean("mongoDbStateRepository")).isTrue();
	}

	@Test
	public void testMongoDisabled() throws Exception {
		load("spring.statemachine.data.mongo.repositories.enabled=false");
		assertThat(context.containsBean("mongoDbStateRepository")).isFalse();
	}

	@Test
	public void testMongoEnabledWhenRedisDisabled() throws Exception {
		load("spring.statemachine.data.redis.repositories.enabled=false");
		assertThat(context.containsBean("mongoDbStateRepository")).isTrue();
	}

	private void load(String... properties) {
		context = new AnnotationConfigApplicationContext();
		if (properties.length > 0) {
			TestPropertyValues.of(properties).applyTo(context);
		}
		context.register(TestConfiguration.class);
		context.register(
				MongoAutoConfiguration.class,
				DataMongoAutoConfiguration.class,
				DataMongoRepositoriesAutoConfiguration.class,
				StateMachineMongoDbRepositoriesAutoConfiguration.class);
		context.refresh();
	}

	// Point AutoConfigurationPackages at this test package rather than MongoDbRepositoryState's
	// package so DataMongoRepositoriesAutoConfiguration does not independently scan and register
	// MongoDbStateRepository when StateMachineMongoDbRepositoriesAutoConfiguration is disabled.
	@Configuration
	@TestAutoConfigurationPackage(TestConfiguration.class)
	protected static class TestConfiguration {
	}
}
