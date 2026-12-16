package com.trackunit.devicecase.bulkupdate;

import java.time.Instant;

/** A row of the bulk_update table. The value is null for a revert, where each device gets its own old value. */
record BulkUpdate(long id, String kind, String settingKey, String value, Instant createdAt) {
}
