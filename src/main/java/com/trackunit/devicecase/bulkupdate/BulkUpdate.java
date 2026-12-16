package com.trackunit.devicecase.bulkupdate;

import java.time.Instant;

/**
 * A row of the bulk_update table, with the counts of its devices.
 * The value is null for a revert, where each device gets its own old value. The revertsId is null for an update.
 */
record BulkUpdate(long id, String kind, String settingKey, String value, Long revertsId, Instant createdAt,
                  DeviceCounts counts) {

    /**
     * Calculated from the counts, so the two can't contradict each other.
     * Public, because GraphQL only reads public methods.
     */
    public String status() {
        if (counts.inProgress() > 0) {
            return "IN_PROGRESS";
        }
        return counts.applied() == counts.total() ? "COMPLETED" : "COMPLETED_WITH_ISSUES";
    }
}
