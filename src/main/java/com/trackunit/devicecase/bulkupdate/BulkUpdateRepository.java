package com.trackunit.devicecase.bulkupdate;

import com.trackunit.devicecase.gateway.DeviceAck;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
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

    /** Returns the id of the new bulk update. It has no value, because each device gets its own old value. */
    long insertRevert(String accountId, String settingKey, long revertsId) {
        return jdbc.sql("""
                        INSERT INTO bulk_update (account_id, kind, setting_key, reverts_id)
                        VALUES (:accountId, 'REVERT', :settingKey, :revertsId)
                        RETURNING id
                        """)
                .param("accountId", accountId)
                .param("settingKey", settingKey)
                .param("revertsId", revertsId)
                .query(Long.class)
                .single();
    }

    /**
     * Empty if there is no such bulk update in this account.
     * A plain join is enough, because every bulk update has at least one device.
     */
    Optional<BulkUpdate> findBulkUpdate(String accountId, long id) {
        return jdbc.sql("""
                        SELECT b.id, b.kind, b.setting_key, b.value, b.reverts_id, b.created_at,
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
                row.getObject("reverts_id", Long.class),
                row.getTimestamp("created_at").toInstant(),
                counts);
    }

    /** The ids of the reverts of a bulk update, oldest first. */
    List<Long> findRevertIds(String accountId, long bulkUpdateId) {
        return jdbc.sql("""
                        SELECT id
                        FROM bulk_update
                        WHERE reverts_id = :id AND account_id = :accountId
                        ORDER BY id
                        """)
                .param("id", bulkUpdateId)
                .param("accountId", accountId)
                .query(Long.class)
                .list();
    }

    /** The serial numbers of the devices that got their old value back through an earlier revert of this update. */
    Set<String> findRestoredDevices(long bulkUpdateId) {
        return jdbc.sql("""
                        SELECT c.serial_number
                        FROM device_change c
                        JOIN bulk_update b ON b.id = c.bulk_update_id
                        WHERE b.reverts_id = :id AND c.state = 'APPLIED'
                        """)
                .param("id", bulkUpdateId)
                .query(String.class)
                .set();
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

    /**
     * Records a device that is left out, so it still shows up in the result.
     *
     * @param requestedValue what the device would have been sent. Null for a revert if the old value is unknown.
     */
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

    /** Stores a device's answer. Devices can answer twice; the second one is ignored. */
    void insertAck(DeviceAck ack) {
        jdbc.sql("""
                        INSERT INTO device_ack (command_id, status, reported_value, reason, received_at)
                        VALUES (:commandId, :status, :reportedValue, :reason, :receivedAt)
                        ON CONFLICT (command_id) DO NOTHING
                        """)
                .param("commandId", ack.commandId())
                .param("status", ack.status().name())
                .param("reportedValue", ack.reportedValue())
                .param("reason", ack.reason())
                .param("receivedAt", Timestamp.from(ack.receivedAt()))
                .update();
    }

    /**
     * Gives every change with a stored answer its final state. An answer whose command id isn't stored yet matches
     * nothing and waits for a later run. TIMED_OUT is included because a late answer still means the device changed.
     */
    void applyAnswers() {
        jdbc.sql("""
                        UPDATE device_change c
                        SET state = CASE
                                WHEN a.status = 'REJECTED' THEN 'FAILED'
                                WHEN a.reported_value = c.requested_value THEN 'APPLIED'
                                ELSE 'APPLIED_WITH_DIFFERENT_VALUE'
                            END,
                            reported_value = a.reported_value,
                            reason = a.reason,
                            updated_at = now()
                        FROM device_ack a
                        WHERE a.command_id = c.command_id
                          AND c.state IN ('SENT', 'TIMED_OUT')
                        """)
                .update();
    }

    void timeOutUnanswered(Duration answerTimeout) {
        jdbc.sql("""
                        UPDATE device_change
                        SET state = 'TIMED_OUT', reason = 'NO_ANSWER', updated_at = now()
                        WHERE state = 'SENT'
                          AND sent_at < now() - make_interval(secs => :seconds)
                        """)
                .param("seconds", toSeconds(answerTimeout))
                .update();
    }

    /** Oldest bulk update first. */
    List<PendingChange> findPending() {
        return jdbc.sql("""
                        SELECT bulk_update_id, serial_number, setting_key, requested_value
                        FROM device_change
                        WHERE state = 'PENDING'
                        ORDER BY bulk_update_id, serial_number
                        """)
                .query(PendingChange.class)
                .list();
    }

    void markSent(PendingChange change, String commandId) {
        jdbc.sql("""
                        UPDATE device_change
                        SET state = 'SENT', command_id = :commandId, sent_at = now(), updated_at = now()
                        WHERE bulk_update_id = :bulkUpdateId AND serial_number = :serialNumber
                        """)
                .param("commandId", commandId)
                .param("bulkUpdateId", change.bulkUpdateId())
                .param("serialNumber", change.serialNumber())
                .update();
    }

    /** Gives up on a change that couldn't be sent. Does nothing if it was created within the limit. */
    void failIfOlderThan(PendingChange change, Duration sendLimit) {
        jdbc.sql("""
                        UPDATE device_change
                        SET state = 'FAILED', reason = 'GATEWAY_UNAVAILABLE', updated_at = now()
                        WHERE bulk_update_id = :bulkUpdateId AND serial_number = :serialNumber
                          AND created_at < now() - make_interval(secs => :seconds)
                        """)
                .param("bulkUpdateId", change.bulkUpdateId())
                .param("serialNumber", change.serialNumber())
                .param("seconds", toSeconds(sendLimit))
                .update();
    }

    /** With decimals, so a limit below a second also works. */
    private static double toSeconds(Duration duration) {
        return duration.toMillis() / 1000.0;
    }
}
