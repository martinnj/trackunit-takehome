package com.trackunit.devicecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.trackunit.devicecase.gateway.DeviceSimulator;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.graphql.test.tester.WebGraphQlTester;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Checks the setup the other tests build on, so a broken setup isn't mistaken for a broken feature. */
@SpringBootTest
@Import(TestSetup.class)
class ApplicationTest {

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private WebGraphQlTester graphQl;

    @Autowired
    private DeviceSimulator simulator;

    /** Fails if the table is missing. The number of rows doesn't matter, because tests share the database. */
    @Test
    void startsWithItsSchemaInPlace() {
        assertThat(jdbc.sql("SELECT count(*) FROM bulk_update").query(Long.class).single()).isNotNegative();
    }

    /** The operation fails without the account header, so this shows that the client sends it. Ids start at 1. */
    @Test
    void theGraphQlClientSendsTheAccountHeader() {
        graphQl.document("{ bulkUpdate(id: 0) { id } }")
                .execute()
                .errors().verify()
                .path("bulkUpdate").valueIsNull();
    }

    /** At normal speed this device needs at least 200 ms, and up to 4 seconds. No other test uses it. */
    @Test
    void theSimulatorAnswersFast() {
        simulator.send("3473247", "operatingMode", "POWER_SAVE");

        await().atMost(Duration.ofSeconds(1)).untilAsserted(() ->
                assertThat(simulator.reportedSettings("3473247")).containsEntry("operatingMode", "POWER_SAVE"));
    }
}
