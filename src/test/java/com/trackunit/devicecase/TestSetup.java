package com.trackunit.devicecase;

import com.trackunit.devicecase.gateway.DeviceSimulator;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.graphql.server.WebGraphQlHandler;
import org.springframework.graphql.test.tester.WebGraphQlTester;
import org.testcontainers.containers.PostgreSQLContainer;

/** What every test that starts the application shares. Use it with {@code @Import(TestSetup.class)}. */
@TestConfiguration(proxyBeanMethods = false)
public class TestSetup {

    /** An empty Postgres in Docker, the same image as in docker-compose.yml. Flyway creates the schema. */
    @Bean
    @ServiceConnection
    PostgreSQLContainer<?> postgres() {
        return new PostgreSQLContainer<>("postgres:17-trixie");
    }

    /**
     * 100 times faster than normal, and without random failures, so a test knows what each device will do.
     * {@code @Primary} makes the application use this one instead of the one in SimulatorConfig, which stays idle.
     */
    @Bean
    @Primary
    DeviceSimulator testDeviceSimulator() {
        return DeviceSimulator.builder()
                .timeScale(0.01)
                .seed(42)
                .gatewayFailureRate(0)
                .deviceBusyRate(0)
                .build();
    }

    /** Calls GraphQL as an account with 260 devices. It skips HTTP, but the header still goes through our interceptor. */
    @Bean
    WebGraphQlTester graphQl(WebGraphQlHandler handler) {
        return WebGraphQlTester.builder(handler).header("X-Account-Id", "acc_nordbyg").build();
    }
}
