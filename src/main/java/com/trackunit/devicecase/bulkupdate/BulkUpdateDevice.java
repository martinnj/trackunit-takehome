package com.trackunit.devicecase.bulkupdate;

import java.time.Instant;

/** What happened to one device in a bulk update. A row of the device_change table. */
record BulkUpdateDevice(String serialNumber, String state, String requestedValue, String reportedValue,
                        String previousValue, String reason, Instant updatedAt) {
}
