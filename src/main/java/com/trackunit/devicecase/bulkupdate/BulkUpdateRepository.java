package com.trackunit.devicecase.bulkupdate;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** All SQL of the service. */
@Repository
class BulkUpdateRepository {

    private final JdbcClient jdbc;

    BulkUpdateRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    BulkUpdate insertUpdate(String accountId, String settingKey, String value) {
        return jdbc.sql("""
                        INSERT INTO bulk_update (account_id, kind, setting_key, value)
                        VALUES (:accountId, 'UPDATE', :settingKey, :value)
                        RETURNING id, kind, setting_key, value, created_at
                        """)
                .param("accountId", accountId)
                .param("settingKey", settingKey)
                .param("value", value)
                .query(BulkUpdate.class)
                .single();
    }

    /**
     * Queues a change for the worker. Returns false, and inserts nothing, if the device already has an open change
     * for this setting. The index device_change_one_open decides that, so it also holds for simultaneous requests.
     *
     * @param previousValue null if unknown
     */
    boolean insertPending(long bulkUpdateId, String serialNumber, String settingKey, String previousValue,
                          String requestedValue) {
        int inserted = jdbc.sql("""
                        INSERT INTO device_change
                            (bulk_update_id, serial_number, setting_key, previous_value, requested_value, state)
                        VALUES (:bulkUpdateId, :serialNumber, :settingKey, :previousValue, :requestedValue, 'PENDING')
                        ON CONFLICT (serial_number, setting_key) WHERE state IN ('PENDING', 'SENT') DO NOTHING
                        """)
                .param("bulkUpdateId", bulkUpdateId)
                .param("serialNumber", serialNumber)
                .param("settingKey", settingKey)
                .param("previousValue", previousValue)
                .param("requestedValue", requestedValue)
                .update();
        return inserted == 1;
    }

    /** Records a device that is left out, so it still shows up in the result. */
    void insertSkipped(long bulkUpdateId, String serialNumber, String settingKey, String requestedValue,
                       String reason) {
        jdbc.sql("""
                        INSERT INTO device_change
                            (bulk_update_id, serial_number, setting_key, requested_value, state, reason)
                        VALUES (:bulkUpdateId, :serialNumber, :settingKey, :requestedValue, 'SKIPPED', :reason)
                        """)
                .param("bulkUpdateId", bulkUpdateId)
                .param("serialNumber", serialNumber)
                .param("settingKey", settingKey)
                .param("requestedValue", requestedValue)
                .param("reason", reason)
                .update();
    }
}
