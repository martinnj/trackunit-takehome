package com.trackunit.devicecase.bulkupdate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.trackunit.devicecase.TestSetup;
import com.trackunit.devicecase.gateway.DeviceSimulator;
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
 * Anna's request "Undo it.", from start to finish. RevertBulkUpdateTest checks the rules one by one; this test checks
 * that they work together, and looks at what the machines are really set to afterwards.
 */
@SpringBootTest
@Import(TestSetup.class)
class UndoItTest {

    private static final String NORMAL = "3427503";
    private static final String ANSWERS_TWICE = "3545267";
    private static final String CHANGED_ON_SITE = "3556384";
    private static final String ALREADY_POWER_SAVE = "3522156";
    private static final String UNKNOWN_MODE = "3433905";
    private static final String ANSWERS_LATE = "3455353";

    @Autowired
    private WebGraphQlTester graphQl;

    @Autowired
    private DeviceSimulator simulator;

    /** The late device is still silent at the first revert, so it takes a second one to restore it. */
    @Test
    void putsTheMachinesBackWithoutOverwritingATechniciansWork() {
        long update = create("POWER_SAVE", List.of(
                NORMAL, ANSWERS_TWICE, CHANGED_ON_SITE, ALREADY_POWER_SAVE, UNKNOWN_MODE, ANSWERS_LATE));
        // Polls often, because the late device is only TIMED_OUT for about half a second.
        await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(50)).untilAsserted(() ->
                assertThat(devicesOf(update)).containsExactlyInAnyOrder(
                        new Device(NORMAL, "APPLIED", null),
                        new Device(ANSWERS_TWICE, "APPLIED", null),
                        new Device(CHANGED_ON_SITE, "APPLIED", null),
                        new Device(ALREADY_POWER_SAVE, "APPLIED", null),
                        new Device(UNKNOWN_MODE, "APPLIED", null),
                        new Device(ANSWERS_LATE, "TIMED_OUT", "NO_ANSWER")));
        simulator.simulateLocalChange(CHANGED_ON_SITE, "operatingMode", "DEEP_SLEEP");

        long firstRevert = revert(update);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(devicesOf(firstRevert)).containsExactlyInAnyOrder(
                        new Device(NORMAL, "APPLIED", null),
                        new Device(ANSWERS_TWICE, "APPLIED", null),
                        new Device(CHANGED_ON_SITE, "SKIPPED", "CHANGED_SINCE"),
                        new Device(ALREADY_POWER_SAVE, "SKIPPED", "NOT_CHANGED_BY_ORIGINAL"),
                        new Device(UNKNOWN_MODE, "SKIPPED", "PREVIOUS_VALUE_UNKNOWN"),
                        new Device(ANSWERS_LATE, "SKIPPED", "ORIGINAL_TIMED_OUT")));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(devicesOf(update)).contains(new Device(ANSWERS_LATE, "APPLIED", null)));
        long secondRevert = revert(update);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(devicesOf(secondRevert)).contains(
                        new Device(NORMAL, "SKIPPED", "ALREADY_REVERTED"),
                        new Device(ANSWERS_LATE, "APPLIED", null)));

        assertThat(modeOf(NORMAL)).isEqualTo("ALWAYS_ON");
        assertThat(modeOf(ANSWERS_TWICE)).isEqualTo("ALWAYS_ON");
        assertThat(modeOf(ANSWERS_LATE)).isEqualTo("ALWAYS_ON");
        assertThat(modeOf(CHANGED_ON_SITE)).isEqualTo("DEEP_SLEEP");
        assertThat(modeOf(ALREADY_POWER_SAVE)).isEqualTo("POWER_SAVE");
        // We don't know what it was before, so it keeps the update's value.
        assertThat(modeOf(UNKNOWN_MODE)).isEqualTo("POWER_SAVE");
    }

    private long create(String mode, List<String> serialNumbers) {
        return graphQl.document("""
                        mutation ($input: CreateBulkUpdateInput!) {
                          createBulkUpdate(input: $input) { bulkUpdate { id } }
                        }
                        """)
                .variable("input",
                        Map.of("settingKey", "operatingMode", "value", mode, "serialNumbers", serialNumbers))
                .execute()
                .path("createBulkUpdate.bulkUpdate.id").entity(Long.class).get();
    }

    private long revert(long id) {
        return graphQl.document("""
                        mutation ($id: ID!) {
                          revertBulkUpdate(id: $id) { bulkUpdate { id } }
                        }
                        """)
                .variable("id", id)
                .execute()
                .path("revertBulkUpdate.bulkUpdate.id").entity(Long.class).get();
    }

    private List<Device> devicesOf(long id) {
        GraphQlTester.Response response = graphQl.document("""
                        query ($id: ID!) {
                          bulkUpdate(id: $id) { devices { serialNumber state reason } }
                        }
                        """)
                .variable("id", id)
                .execute();
        return response.path("bulkUpdate.devices").entityList(Device.class).get();
    }

    private String modeOf(String serialNumber) {
        return simulator.reportedSettings(serialNumber).get("operatingMode");
    }

    private record Device(String serialNumber, String state, String reason) {
    }
}
