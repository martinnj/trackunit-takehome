package com.trackunit.devicecase.bulkupdate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** All SQL of the service. */
@Repository
class BulkUpdateRepository {

    private final JdbcClient jdbc;

    BulkUpdateRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Returns the id of the new bulk update. */
    long insertUpdate(String accountId, String settingKey, String value) {
        return jdbc.sql("""
                        INSERT INTO bulk_update (account_id, kind, setting_key, value)
                        VALUES (:accountId, 'UPDATE', :settingKey, :value)
                        RETURNING id
                        """)
                .param("accountId", accountId)
                .param("settingKey", settingKey)
                .param("value", value)
                .query(Long.class)
                .single();
    }

    /**
     * Empty if there is no such bulk update in this account.
     * A plain join is enough, because every bulk update has at least one device.
     */
    Optional<BulkUpdate> findBulkUpdate(String accountId, long id) {
        return jdbc.sql("""
                        SELECT b.id, b.kind, b.setting_key, b.value, b.created_at,
                               count(*) AS total,
                               count(*) FILTER (WHERE c.state IN ('PENDING', 'SENT')) AS in_progress,
                               count(*) FILTER (WHERE c.state = 'APPLIED') AS applied,
                               count(*) FILTER (WHERE c.state = 'APPLIED_WITH_DIFFERENT_VALUE')
                                   AS applied_with_different_value,
                               count(*) FILTER (WHERE c.state = 'FAILED') AS failed,
                               count(*) FILTER (WHERE c.state = 'TIMED_OUT') AS timed_out,
                               count(*) FILTER (WHERE c.state = 'SKIPPED') AS skipped
                        FROM bulk_update b
                        JOIN device_change c ON c.bulk_update_id = b.id
                        WHERE b.id = :id AND b.account_id = :accountId
                        GROUP BY b.id
                        """)
                .param("id", id)
                .param("accountId", accountId)
                .query(BulkUpdateRepository::toBulkUpdate)
                .optional();
    }

    private static BulkUpdate toBulkUpdate(ResultSet row, int rowNumber) throws SQLException {
        DeviceCounts counts = new DeviceCounts(
                row.getInt("total"),
                row.getInt("in_progress"),
                row.getInt("applied"),
                row.getInt("applied_with_different_value"),
                row.getInt("failed"),
                row.getInt("timed_out"),
                row.getInt("skipped"));
        return new BulkUpdate(
                row.getLong("id"),
                row.getString("kind"),
                row.getString("setting_key"),
                row.getString("value"),
                row.getTimestamp("created_at").toInstant(),
                counts);
    }

    /** In serial number order. Empty if there is no such bulk update in this account. */
    List<BulkUpdateDevice> findDevices(String accountId, long bulkUpdateId) {
        return jdbc.sql("""
                        SELECT c.serial_number, c.state, c.requested_value, c.reported_value, c.previous_value,
                               c.reason, c.updated_at
                        FROM device_change c
                        JOIN bulk_update b ON b.id = c.bulk_update_id
                        WHERE b.id = :id AND b.account_id = :accountId
                        ORDER BY c.serial_number
                        """)
                .param("id", bulkUpdateId)
                .param("accountId", accountId)
                .query(BulkUpdateDevice.class)
                .list();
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
