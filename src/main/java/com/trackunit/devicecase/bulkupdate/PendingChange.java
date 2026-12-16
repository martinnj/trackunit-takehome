package com.trackunit.devicecase.bulkupdate;

/** A change that still has to be sent. A PENDING row of the device_change table. */
record PendingChange(long bulkUpdateId, String serialNumber, String settingKey, String requestedValue) {
}
