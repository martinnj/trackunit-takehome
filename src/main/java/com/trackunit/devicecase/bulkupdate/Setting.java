package com.trackunit.devicecase.bulkupdate;

import java.util.Optional;
import java.util.Set;

/** The settings a bulk update can change, with the values and device models each one allows. */
enum Setting {
    OPERATING_MODE("operatingMode", Set.of("TU600", "TU700")),
    REPORTING_INTERVAL_SECONDS("reportingIntervalSeconds", Set.of("TU600", "TU700", "GW200")),
    INPUT1_OFFSET_HOURS("input1OffsetHours", Set.of("TU600", "TU700"));

    private static final Set<String> OPERATING_MODES = Set.of("ALWAYS_ON", "POWER_SAVE", "DEEP_SLEEP");

    private final String key;
    private final Set<String> models;

    Setting(String key, Set<String> models) {
        this.key = key;
        this.models = models;
    }

    /** Empty if there is no setting with this key. */
    static Optional<Setting> fromKey(String key) {
        for (Setting setting : values()) {
            if (setting.key.equals(key)) {
                return Optional.of(setting);
            }
        }
        return Optional.empty();
    }

    /** The name the gateway uses for this setting. */
    String key() {
        return key;
    }

    boolean supportsModel(String model) {
        return models.contains(model);
    }

    /**
     * Returns the value trimmed and without leading zeros, so it can be compared with reported values as text.
     * Empty if the value is not allowed for this setting.
     */
    Optional<String> normalise(String value) {
        String trimmed = value.trim();
        return switch (this) {
            case OPERATING_MODE -> OPERATING_MODES.contains(trimmed) ? Optional.of(trimmed) : Optional.empty();
            case REPORTING_INTERVAL_SECONDS -> normaliseInteger(trimmed, 30, 3600);
            case INPUT1_OFFSET_HOURS -> normaliseInteger(trimmed, 0, 99_999);
        };
    }

    private static Optional<String> normaliseInteger(String value, int min, int max) {
        try {
            int number = Integer.parseInt(value);
            return number >= min && number <= max ? Optional.of(String.valueOf(number)) : Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
