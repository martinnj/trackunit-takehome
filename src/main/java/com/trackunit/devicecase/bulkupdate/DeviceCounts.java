package com.trackunit.devicecase.bulkupdate;

/** How many devices of a bulk update are in each state. {@code inProgress} covers both PENDING and SENT. */
record DeviceCounts(int total, int inProgress, int applied, int appliedWithDifferentValue, int failed, int timedOut,
                    int skipped) {
}
