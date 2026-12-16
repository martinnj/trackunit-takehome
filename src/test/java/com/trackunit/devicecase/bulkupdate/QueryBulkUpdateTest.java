package com.trackunit.devicecase.bulkupdate;

import static org.assertj.core.api.Assertions.assertThat;

import com.trackunit.devicecase.TestSetup;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.graphql.test.tester.GraphQlTester;
import org.springframework.graphql.test.tester.WebGraphQlTester;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Reads bulk updates through GraphQL. The devices are inserted straight into the database, so each test can choose
 * their states without waiting for real answers.
 */
@SpringBootTest
@Import(TestSetup.class)
class QueryBulkUpdateTest {

    @Autowired
    private WebGraphQlTester graphQl;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void showsWhatHappenedToEachDevice() {
        long id = insertBulkUpdate();
        // A GW200 that raised the interval, and a device that refused. Inserted in the wrong order on purpose.
        jdbc.sql("""
                        INSERT INTO device_change (bulk_update_id, serial_number, setting_key, previous_value,
                                                   requested_value, reported_value, state, reason)
                        VALUES (:id, '2', 'reportingIntervalSeconds', NULL, '30', NULL, 'FAILED', 'DEVICE_BUSY'),
                               (:id, '1', 'reportingIntervalSeconds', '300', '30', '60',
                                'APPLIED_WITH_DIFFERENT_VALUE', NULL)
                        """)
                .param("id", id)
                .update();

        GraphQlTester.Response response = query(graphQl, id);

        response.path("bulkUpdate.settingKey").entity(String.class).isEqualTo("reportingIntervalSeconds");
        response.path("bulkUpdate.value").entity(String.class).isEqualTo("30");
        response.path("bulkUpdate.devices").entityList(Device.class).containsExactly(
                new Device("1", "APPLIED_WITH_DIFFERENT_VALUE", "30", "60", "300", null),
                new Device("2", "FAILED", "30", null, null, "DEVICE_BUSY"));
    }

    @Test
    void anotherAccountGetsNull() {
        long id = insertBulkUpdate("APPLIED");
        WebGraphQlTester otherAccount = graphQl.mutate()
                .headers(headers -> headers.set("X-Account-Id", "acc_alpenrent"))
                .build();

        query(graphQl, id).path("bulkUpdate").hasValue();
        query(otherAccount, id).path("bulkUpdate").valueIsNull();
    }

    /** Every state is in exactly one count. The number of devices differs per count, so a mix-up is noticed. */
    @Test
    void theCountsAddUpToTheTotal() {
        long id = insertBulkUpdate(
                "SENT",
                "APPLIED", "APPLIED",
                "APPLIED_WITH_DIFFERENT_VALUE", "APPLIED_WITH_DIFFERENT_VALUE", "APPLIED_WITH_DIFFERENT_VALUE",
                "FAILED", "FAILED", "FAILED", "FAILED",
                "TIMED_OUT", "TIMED_OUT", "TIMED_OUT", "TIMED_OUT", "TIMED_OUT",
                "SKIPPED", "SKIPPED", "SKIPPED", "SKIPPED", "SKIPPED", "SKIPPED");

        DeviceCounts counts = query(graphQl, id).path("bulkUpdate.counts").entity(DeviceCounts.class).get();

        assertThat(counts).isEqualTo(new DeviceCounts(21, 1, 2, 3, 4, 5, 6));
    }

    /** Anna must not read "completed" while a device can still change, whatever happened to the others. */
    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "SENT"})
    void isInProgressWhileADeviceIsOpen(String openState) {
        assertThat(statusOf(insertBulkUpdate("APPLIED", "FAILED", openState))).isEqualTo("IN_PROGRESS");
    }

    @Test
    void isCompletedWhenEveryDeviceApplied() {
        assertThat(statusOf(insertBulkUpdate("APPLIED", "APPLIED"))).isEqualTo("COMPLETED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"APPLIED_WITH_DIFFERENT_VALUE", "FAILED", "TIMED_OUT", "SKIPPED"})
    void hasIssuesWhenOneDeviceEndedInAnyOtherState(String state) {
        assertThat(statusOf(insertBulkUpdate("APPLIED", state))).isEqualTo("COMPLETED_WITH_ISSUES");
    }

    private String statusOf(long id) {
        return query(graphQl, id).path("bulkUpdate.status").entity(String.class).get();
    }

    /** Asks for every field, so a field that can't be read fails the test. */
    private static GraphQlTester.Response query(WebGraphQlTester client, long id) {
        return client.document("""
                        query ($id: ID!) {
                          bulkUpdate(id: $id) {
                            id kind status settingKey value createdAt
                            counts { total inProgress applied appliedWithDifferentValue failed timedOut skipped }
                            devices {
                              serialNumber state requestedValue reportedValue previousValue reason updatedAt
                            }
                          }
                        }
                        """)
                .variable("id", id)
                .execute();
    }

    /** Adds one device per state. */
    private long insertBulkUpdate(String... states) {
        long id = jdbc.sql("""
                        INSERT INTO bulk_update (account_id, kind, setting_key, value)
                        VALUES ('acc_nordbyg', 'UPDATE', 'reportingIntervalSeconds', '30')
                        RETURNING id
                        """)
                .query(Long.class)
                .single();
        for (int i = 0; i < states.length; i++) {
            // Made-up serial numbers, different per update, because a device can have only one open change.
            // The worker sends PENDING rows, so those need a real device. This one never answers.
            String serialNumber = states[i].equals("PENDING") ? "3430306" : "query-test-" + id + "-" + i;
            jdbc.sql("""
                            INSERT INTO device_change (bulk_update_id, serial_number, setting_key, requested_value,
                                                       state, sent_at)
                            VALUES (:id, :serialNumber, 'reportingIntervalSeconds', '30', :state, now())
                            """)
                    .param("id", id)
                    .param("serialNumber", serialNumber)
                    .param("state", states[i])
                    .update();
        }
        return id;
    }

    private record Device(String serialNumber, String state, String requestedValue, String reportedValue,
                          String previousValue, String reason) {
    }
}
