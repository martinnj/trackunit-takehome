package com.trackunit.devicecase.bulkupdate;

import static com.trackunit.devicecase.bulkupdate.Setting.INPUT1_OFFSET_HOURS;
import static com.trackunit.devicecase.bulkupdate.Setting.OPERATING_MODE;
import static com.trackunit.devicecase.bulkupdate.Setting.REPORTING_INTERVAL_SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SettingTest {

    @ParameterizedTest
    @CsvSource({
            "REPORTING_INTERVAL_SECONDS, 30",
            "REPORTING_INTERVAL_SECONDS, 3600",
            "INPUT1_OFFSET_HOURS, 0",
            "INPUT1_OFFSET_HOURS, 99999"
    })
    void acceptsTheLimitsOfEachRange(Setting setting, String value) {
        assertThat(setting.normalise(value)).contains(value);
    }

    @ParameterizedTest
    @CsvSource({
            "REPORTING_INTERVAL_SECONDS, 29",
            "REPORTING_INTERVAL_SECONDS, 3601",
            "INPUT1_OFFSET_HOURS, -1",
            "INPUT1_OFFSET_HOURS, 100000"
    })
    void rejectsValuesJustOutsideEachRange(Setting setting, String value) {
        assertThat(setting.normalise(value)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "abc", "60.5", "99999999999"})
    void rejectsValuesThatAreNotIntegers(String value) {
        assertThat(REPORTING_INTERVAL_SECONDS.normalise(value)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ALWAYS_ON", "POWER_SAVE", "DEEP_SLEEP"})
    void acceptsEveryOperatingMode(String mode) {
        assertThat(OPERATING_MODE.normalise(mode)).contains(mode);
    }

    @Test
    void rejectsAnUnknownOperatingMode() {
        assertThat(OPERATING_MODE.normalise("TURBO")).isEmpty();
    }

    /** A GW200 sent "060" reports "60", which would look like a different value. */
    @Test
    void normalisesValuesSoTheyCompareAsText() {
        assertThat(REPORTING_INTERVAL_SECONDS.normalise("060")).contains("60");
        assertThat(REPORTING_INTERVAL_SECONDS.normalise(" 60 ")).contains("60");
        assertThat(OPERATING_MODE.normalise(" POWER_SAVE ")).contains("POWER_SAVE");
    }

    @Test
    void onlyTheReportingIntervalIsSupportedByAGw200() {
        assertThat(REPORTING_INTERVAL_SECONDS.supportsModel("GW200")).isTrue();
        assertThat(OPERATING_MODE.supportsModel("GW200")).isFalse();
        assertThat(INPUT1_OFFSET_HOURS.supportsModel("GW200")).isFalse();
    }

    @Test
    void findsASettingByItsGatewayKey() {
        assertThat(Setting.fromKey("operatingMode")).contains(OPERATING_MODE);
        assertThat(Setting.fromKey("reportingIntervalSeconds")).contains(REPORTING_INTERVAL_SECONDS);
        assertThat(Setting.fromKey("input1OffsetHours")).contains(INPUT1_OFFSET_HOURS);
        assertThat(Setting.fromKey("volume")).isEmpty();
    }
}
