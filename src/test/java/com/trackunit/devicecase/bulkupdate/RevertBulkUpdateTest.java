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
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The rules for which devices a revert restores. Updates and reverts go through GraphQL and really run on the
 * simulator. Each test uses its own devices, because the tests share the simulator and the database.
 */
@SpringBootTest
@Import(TestSetup.class)
class RevertBulkUpdateTest {

    private static final String MODE = "operatingMode";
    private static final String INTERVAL = "reportingIntervalSeconds";

    @Autowired
    private WebGraphQlTester graphQl;

    @Autowired
    private DeviceSimulator simulator;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void aDeviceGetsItsOldValueBack() {
        String device = "3524349";
        long update = createAndFinish(MODE, "POWER_SAVE", device);
        assertThat(valueOn(device, MODE)).isEqualTo("POWER_SAVE");

        long revert = revertAndFinish(update);

        assertThat(valueOn(device, MODE)).isEqualTo("ALWAYS_ON");
        assertThat(devicesOf(revert)).containsExactly(
                new Device(device, "APPLIED", "POWER_SAVE", "ALWAYS_ON", "ALWAYS_ON", null));
    }

    /** Anna must be able to get from an update to its revert and back. */
    @Test
    void anUpdateAndItsRevertLinkToEachOther() {
        long update = createAndFinish(MODE, "POWER_SAVE", "3494254");
        long revert = revertAndFinish(update);

        GraphQlTester.Response original = query(update);
        original.path("bulkUpdate.kind").entity(String.class).isEqualTo("UPDATE");
        original.path("bulkUpdate.reverts").valueIsNull();
        original.path("bulkUpdate.revertedBy[*].id").entityList(Long.class).containsExactly(revert);

        GraphQlTester.Response reverting = query(revert);
        reverting.path("bulkUpdate.kind").entity(String.class).isEqualTo("REVERT");
        reverting.path("bulkUpdate.value").valueIsNull();
        reverting.path("bulkUpdate.reverts.id").entity(Long.class).isEqualTo(update);
        reverting.path("bulkUpdate.revertedBy").entityList(Object.class).hasSize(0);
    }

    /** Anna must see why a device was not restored, and we must not send a guess to a machine. */
    @Test
    void devicesWithNothingToRestoreAreLeftOutWithAReason() {
        String alreadyInDeepSleep = "3540139";
        String unknownMode = "3470457";
        String oldFirmware = "3559528";
        String gw200 = "3475919";
        String neverAnswers = "3524934";
        long update = createAndFinish(MODE, "DEEP_SLEEP",
                alreadyInDeepSleep, unknownMode, oldFirmware, gw200, neverAnswers);

        long revert = revertAndFinish(update);

        assertThat(devicesOf(revert)).containsExactlyInAnyOrder(
                skipped(alreadyInDeepSleep, "DEEP_SLEEP", "NOT_CHANGED_BY_ORIGINAL"),
                skipped(unknownMode, null, "PREVIOUS_VALUE_UNKNOWN"),
                skipped(oldFirmware, "ALWAYS_ON", "NOT_CHANGED_BY_ORIGINAL"),
                skipped(gw200, null, "NOT_CHANGED_BY_ORIGINAL"),
                skipped(neverAnswers, "ALWAYS_ON", "ORIGINAL_TIMED_OUT"));
    }

    /** Someone on site chose that value for a reason. The other devices are still restored. */
    @Test
    void aTechniciansChangeSurvivesARevert() {
        String changedOnSite = "3455323";
        String untouched = "3522614";
        long update = createAndFinish(MODE, "POWER_SAVE", changedOnSite, untouched);
        simulator.simulateLocalChange(changedOnSite, MODE, "DEEP_SLEEP");

        long revert = revertAndFinish(update);

        assertThat(devicesOf(revert)).containsExactlyInAnyOrder(
                skipped(changedOnSite, "ALWAYS_ON", "CHANGED_SINCE"),
                new Device(untouched, "APPLIED", "POWER_SAVE", "ALWAYS_ON", "ALWAYS_ON", null));
        assertThat(valueOn(changedOnSite, MODE)).isEqualTo("DEEP_SLEEP");
        assertThat(valueOn(untouched, MODE)).isEqualTo("ALWAYS_ON");
    }

    /** It was asked for 30 and reports 60. Comparing with the requested value would look like someone changed it. */
    @Test
    void aDeviceThatAppliedAnotherValueIsRestored() {
        String gw200 = "3537156";
        long update = createAndFinish(INTERVAL, "30", gw200);
        assertThat(valueOn(gw200, INTERVAL)).isEqualTo("60");

        long revert = revertAndFinish(update);

        assertThat(devicesOf(revert)).containsExactly(new Device(gw200, "APPLIED", "60", "300", "300", null));
        assertThat(valueOn(gw200, INTERVAL)).isEqualTo("300");
    }

    /**
     * Two open changes could be applied in either order. Uses a device that answers slowly, so the newer update is
     * still open when the revert arrives. It also shows that a change confirmed after the timeout counts as a change.
     */
    @Test
    void aDeviceWithANewerOpenChangeIsLeftOut() {
        String slow = "3501543";
        long update = create(MODE, "POWER_SAVE", slow);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(devicesOf(update)).extracting(Device::state).containsExactly("APPLIED"));
        create(MODE, "DEEP_SLEEP", slow);

        long revert = revertAndFinish(update);

        assertThat(devicesOf(revert)).containsExactly(skipped(slow, "ALWAYS_ON", "CHANGE_IN_PROGRESS"));
    }

    /** While it runs we don't know yet what it changed. Uses a device that never answers, so it is still running. */
    @Test
    void aRunningUpdateCantBeReverted() {
        long update = create(MODE, "DEEP_SLEEP", "3529198");

        assertRefused(graphQl, update, "ORIGINAL_IN_PROGRESS");
    }

    /** The answer is the same for both, so the API doesn't reveal that another account's update exists. */
    @Test
    void anUnknownUpdateOrOneOfAnotherAccountCantBeReverted() {
        long update = createAndFinish(MODE, "POWER_SAVE", "3516834");
        WebGraphQlTester otherAccount = graphQl.mutate()
                .headers(headers -> headers.set("X-Account-Id", "acc_alpenrent"))
                .build();

        assertRefused(graphQl, 0, "NOT_FOUND");
        assertRefused(otherAccount, update, "NOT_FOUND");
    }

    /** Reverting again is how Anna retries the devices that were busy the first time. */
    @Test
    void aSecondRevertOnlyRetriesTheDevicesThatWereNotRestored() {
        String restored = "3503045";
        String busy = "3447592";
        long update = createAndFinish(MODE, "POWER_SAVE", restored, busy);
        long firstRevert = revertAndFinish(update);
        // The test simulator is never busy, so make it look as if this device refused the first revert.
        jdbc.sql("""
                        UPDATE device_change SET state = 'FAILED', reported_value = NULL, reason = 'DEVICE_BUSY'
                        WHERE bulk_update_id = :id AND serial_number = :serialNumber
                        """)
                .param("id", firstRevert)
                .param("serialNumber", busy)
                .update();
        simulator.simulateLocalChange(busy, MODE, "POWER_SAVE");

        long secondRevert = revertAndFinish(update);

        assertThat(devicesOf(secondRevert)).containsExactlyInAnyOrder(
                skipped(restored, "ALWAYS_ON", "ALREADY_REVERTED"),
                new Device(busy, "APPLIED", "POWER_SAVE", "ALWAYS_ON", "ALWAYS_ON", null));
        assertThat(valueOn(busy, MODE)).isEqualTo("ALWAYS_ON");
    }

    /** A redo. The original stays reverted after it, so undoing the redo means reverting the redo. */
    @Test
    void revertingARevertBringsTheUpdatesValueBack() {
        String device = "3574385";
        long update = createAndFinish(MODE, "POWER_SAVE", device);
        long revert = revertAndFinish(update);

        long redo = revertAndFinish(revert);

        assertThat(valueOn(device, MODE)).isEqualTo("POWER_SAVE");
        assertThat(devicesOf(redo)).containsExactly(
                new Device(device, "APPLIED", "ALWAYS_ON", "POWER_SAVE", "POWER_SAVE", null));

        assertThat(devicesOf(revertAndFinish(update))).containsExactly(
                skipped(device, "ALWAYS_ON", "ALREADY_REVERTED"));
        revertAndFinish(redo);
        assertThat(valueOn(device, MODE)).isEqualTo("ALWAYS_ON");
    }

    private long createAndFinish(String settingKey, String value, String... serialNumbers) {
        long id = create(settingKey, value, serialNumbers);
        waitUntilFinished(id);
        return id;
    }

    private long create(String settingKey, String value, String... serialNumbers) {
        return graphQl.document("""
                        mutation ($input: CreateBulkUpdateInput!) {
                          createBulkUpdate(input: $input) { bulkUpdate { id } }
                        }
                        """)
                .variable("input",
                        Map.of("settingKey", settingKey, "value", value, "serialNumbers", List.of(serialNumbers)))
                .execute()
                .path("createBulkUpdate.bulkUpdate.id").entity(Long.class).get();
    }

    private long revertAndFinish(long id) {
        GraphQlTester.Response response = revert(graphQl, id);
        response.path("revertBulkUpdate.errors").entityList(Object.class).hasSize(0);
        long revertId = response.path("revertBulkUpdate.bulkUpdate.id").entity(Long.class).get();
        waitUntilFinished(revertId);
        return revertId;
    }

    private void assertRefused(WebGraphQlTester client, long id, String code) {
        long before = countBulkUpdates();

        GraphQlTester.Response response = revert(client, id);

        response.path("revertBulkUpdate.bulkUpdate").valueIsNull();
        response.path("revertBulkUpdate.errors[*].code").entityList(String.class).containsExactly(code);
        assertThat(countBulkUpdates()).isEqualTo(before);
    }

    private static GraphQlTester.Response revert(WebGraphQlTester client, long id) {
        return client.document("""
                        mutation ($id: ID!) {
                          revertBulkUpdate(id: $id) { bulkUpdate { id } errors { code message } }
                        }
                        """)
                .variable("id", id)
                .execute();
    }

    private void waitUntilFinished(long id) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                query(id).path("bulkUpdate.status").entity(String.class).isNotEqualTo("IN_PROGRESS"));
    }

    private List<Device> devicesOf(long id) {
        return query(id).path("bulkUpdate.devices").entityList(Device.class).get();
    }

    private GraphQlTester.Response query(long id) {
        return graphQl.document("""
                        query ($id: ID!) {
                          bulkUpdate(id: $id) {
                            kind status value reverts { id } revertedBy { id }
                            devices { serialNumber state previousValue requestedValue reportedValue reason }
                          }
                        }
                        """)
                .variable("id", id)
                .execute();
    }

    private String valueOn(String serialNumber, String settingKey) {
        return simulator.reportedSettings(serialNumber).get(settingKey);
    }

    private long countBulkUpdates() {
        return jdbc.sql("SELECT count(*) FROM bulk_update").query(Long.class).single();
    }

    private static Device skipped(String serialNumber, String requestedValue, String reason) {
        return new Device(serialNumber, "SKIPPED", null, requestedValue, null, reason);
    }

    private record Device(String serialNumber, String state, String previousValue, String requestedValue,
                          String reportedValue, String reason) {
    }
}
