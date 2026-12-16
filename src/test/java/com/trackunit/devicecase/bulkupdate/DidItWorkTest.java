package com.trackunit.devicecase.bulkupdate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.trackunit.devicecase.TestSetup;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.graphql.test.tester.GraphQlTester;
import org.springframework.graphql.test.tester.WebGraphQlTester;

/**
 * Anna's question "Did it work?", from start to finish: everything goes through GraphQL, and the scheduled worker and
 * the simulator do the rest in the background.
 */
@SpringBootTest
@Import(TestSetup.class)
class DidItWorkTest {

    private static final String NORMAL = "3416459";
    private static final String OLD_FIRMWARE = "3456281";
    private static final String ANSWERS_TWICE = "3469324";
    private static final String NEVER_ANSWERS = "3433545";
    private static final String ANSWERS_LATE = "3503279";
    private static final String GW200 = "3558895";

    @Autowired
    private WebGraphQlTester graphQl;

    /** Every way a device can behave, in one update. The late device must first time out and then be corrected. */
    @Test
    void showsWhatHappenedToEveryDevice() {
        long id = create("operatingMode", "DEEP_SLEEP",
                List.of(NORMAL, OLD_FIRMWARE, ANSWERS_TWICE, NEVER_ANSWERS, ANSWERS_LATE, GW200));
        assertThat(statusOf(id)).isEqualTo("IN_PROGRESS");

        // Polls often, because the late device is only TIMED_OUT for about half a second.
        await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(50)).untilAsserted(() ->
                assertThat(devicesOf(id)).containsExactlyInAnyOrder(
                        new Device(NORMAL, "APPLIED", "DEEP_SLEEP", null),
                        new Device(OLD_FIRMWARE, "FAILED", null, "UNSUPPORTED_BY_FIRMWARE"),
                        new Device(ANSWERS_TWICE, "APPLIED", "DEEP_SLEEP", null),
                        new Device(NEVER_ANSWERS, "TIMED_OUT", null, "NO_ANSWER"),
                        new Device(ANSWERS_LATE, "TIMED_OUT", null, "NO_ANSWER"),
                        new Device(GW200, "SKIPPED", null, "SETTING_NOT_SUPPORTED")));
        assertThat(statusOf(id)).isEqualTo("COMPLETED_WITH_ISSUES");

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(devicesOf(id)).contains(new Device(ANSWERS_LATE, "APPLIED", "DEEP_SLEEP", null)));
        assertThat(devicesOf(id)).contains(new Device(NEVER_ANSWERS, "TIMED_OUT", null, "NO_ANSWER"));
    }

    /** "Applied" is not enough: a GW200 can't report more often than every 60 seconds, and Anna should see that. */
    @Test
    void showsWhenADeviceAppliedAnotherValue() {
        long id = create("reportingIntervalSeconds", "30", List.of(GW200));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(devicesOf(id)).containsExactly(
                        new Device(GW200, "APPLIED_WITH_DIFFERENT_VALUE", "60", null)));
        assertThat(statusOf(id)).isEqualTo("COMPLETED_WITH_ISSUES");
    }

    private long create(String settingKey, String value, List<String> serialNumbers) {
        return graphQl.document("""
                        mutation ($input: CreateBulkUpdateInput!) {
                          createBulkUpdate(input: $input) { bulkUpdate { id } }
                        }
                        """)
                .variable("input", Map.of("settingKey", settingKey, "value", value, "serialNumbers", serialNumbers))
                .execute()
                .path("createBulkUpdate.bulkUpdate.id").entity(Long.class).get();
    }

    private String statusOf(long id) {
        return query(id).path("bulkUpdate.status").entity(String.class).get();
    }

    private List<Device> devicesOf(long id) {
        return query(id).path("bulkUpdate.devices").entityList(Device.class).get();
    }

    private GraphQlTester.Response query(long id) {
        return graphQl.document("""
                        query ($id: ID!) {
                          bulkUpdate(id: $id) { status devices { serialNumber state reportedValue reason } }
                        }
                        """)
                .variable("id", id)
                .execute();
    }

    private record Device(String serialNumber, String state, String reportedValue, String reason) {
    }
}
