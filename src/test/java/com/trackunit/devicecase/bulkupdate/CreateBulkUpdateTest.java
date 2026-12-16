package com.trackunit.devicecase.bulkupdate;

import static org.assertj.core.api.Assertions.assertThat;

import com.trackunit.devicecase.TestSetup;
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
 * Creates updates through GraphQL and reads the stored devices from the database.
 *
 * <p>The tests share that database, so each one uses its own devices. They check whether a device was left out rather
 * than whether it is PENDING, because the worker may already have sent it.
 */
@SpringBootTest
@Import(TestSetup.class)
class CreateBulkUpdateTest {

    @Autowired
    private WebGraphQlTester graphQl;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void aRejectedRequestStoresNothing() {
        long before = countBulkUpdates();

        assertRejected("operatingMode", "TURBO", List.of("3400061"), "INVALID_VALUE");
        assertRejected("volume", "11", List.of("3400061"), "UNKNOWN_SETTING");
        assertRejected("operatingMode", "POWER_SAVE", List.of(), "NO_DEVICES");

        assertThat(countBulkUpdates()).isEqualTo(before);
    }

    /** One mistyped serial number must not stop the other devices, and every device must be accounted for. */
    @Test
    void aBadDeviceIsLeftOutWithoutStoppingTheOthers() {
        String good = "3591219";
        String goodWithUnknownMode = "3428692";
        String notADevice = "0000000";
        String ofAnotherAccount = "3598789";
        String gw200 = "3558895";

        long id = create("operatingMode", "POWER_SAVE",
                List.of(good, goodWithUnknownMode, notADevice, ofAnotherAccount, gw200));

        assertThat(devicesOf(id)).containsExactlyInAnyOrder(
                new StoredDevice(good, "ALWAYS_ON", "POWER_SAVE", false, null),
                new StoredDevice(goodWithUnknownMode, null, "POWER_SAVE", false, null),
                new StoredDevice(notADevice, null, "POWER_SAVE", true, "UNKNOWN_DEVICE"),
                new StoredDevice(ofAnotherAccount, null, "POWER_SAVE", true, "UNKNOWN_DEVICE"),
                new StoredDevice(gw200, null, "POWER_SAVE", true, "SETTING_NOT_SUPPORTED"));
    }

    /** Without this, a serial number pasted twice would be reported as a conflict with itself. */
    @Test
    void spacesDuplicatesAndLeadingZerosAreCleanedUp() {
        long id = create("reportingIntervalSeconds", " 060 ", List.of("3526228", " 3526228 "));

        assertThat(devicesOf(id)).containsExactly(new StoredDevice("3526228", "300", "60", false, null));
    }

    /** Uses a device that never answers, so the first change is still open when the second one arrives. */
    @Test
    void aDeviceHasOneOpenChangePerSetting() {
        String silent = "3515463";
        String free = "3581418";
        create("reportingIntervalSeconds", "300", List.of(silent));

        long sameSetting = create("reportingIntervalSeconds", "600", List.of(silent, free));
        long otherSetting = create("input1OffsetHours", "5", List.of(silent));

        assertThat(devicesOf(sameSetting)).containsExactlyInAnyOrder(
                new StoredDevice(silent, null, "600", true, "CHANGE_IN_PROGRESS"),
                new StoredDevice(free, "60", "600", false, null));
        assertThat(devicesOf(otherSetting)).containsExactly(new StoredDevice(silent, "0", "5", false, null));
    }

    private long create(String settingKey, String value, List<String> serialNumbers) {
        GraphQlTester.Response response = send(settingKey, value, serialNumbers);
        response.path("createBulkUpdate.errors").entityList(Object.class).hasSize(0);
        return response.path("createBulkUpdate.bulkUpdate.id").entity(Long.class).get();
    }

    private void assertRejected(String settingKey, String value, List<String> serialNumbers, String code) {
        GraphQlTester.Response response = send(settingKey, value, serialNumbers);
        response.path("createBulkUpdate.bulkUpdate").valueIsNull();
        response.path("createBulkUpdate.errors[*].code").entityList(String.class).containsExactly(code);
    }

    /** Asks for every field, so a field that can't be read fails the test. */
    private GraphQlTester.Response send(String settingKey, String value, List<String> serialNumbers) {
        return graphQl.document("""
                        mutation ($input: CreateBulkUpdateInput!) {
                          createBulkUpdate(input: $input) {
                            bulkUpdate { id kind status settingKey value createdAt counts { total } devices { state } }
                            errors { code message }
                          }
                        }
                        """)
                .variable("input", Map.of("settingKey", settingKey, "value", value, "serialNumbers", serialNumbers))
                .execute();
    }

    private long countBulkUpdates() {
        return jdbc.sql("SELECT count(*) FROM bulk_update").query(Long.class).single();
    }

    private List<StoredDevice> devicesOf(long bulkUpdateId) {
        return jdbc.sql("""
                        SELECT serial_number, previous_value, requested_value, state = 'SKIPPED' AS skipped, reason
                        FROM device_change
                        WHERE bulk_update_id = :id
                        """)
                .param("id", bulkUpdateId)
                .query(StoredDevice.class)
                .list();
    }

    private record StoredDevice(String serialNumber, String previousValue, String requestedValue, boolean skipped,
                                String reason) {
    }
}
