package com.trackunit.devicecase.bulkupdate;

import static org.assertj.core.api.Assertions.assertThat;

import com.trackunit.devicecase.TestSetup;
import com.trackunit.devicecase.gateway.AckStatus;
import com.trackunit.devicecase.gateway.DeviceAck;
import com.trackunit.devicecase.gateway.DeviceSimulator;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Situations the normal simulator can't produce on demand. The scheduled worker is kept quiet with a long interval, so
 * each test decides what happens and when.
 */
@SpringBootTest(properties = "bulk-update.worker-interval=1h")
@Import(TestSetup.class)
class BulkUpdateWorkerTest {

    @Autowired
    private BulkUpdateRepository repository;

    @Autowired
    private JdbcClient jdbc;

    /** A short outage must not cost Anna a device, and a long one must not leave the update running forever. */
    @Test
    void keepsTryingWhileTheGatewayIsUnavailableUntilTheLimit() {
        PendingChange change = insertPendingChange("3416459");
        try (DeviceSimulator unavailable = DeviceSimulator.builder().gatewayFailureRate(1).build()) {
            BulkUpdateWorker worker = new BulkUpdateWorker(repository, unavailable,
                    new BulkUpdateProperties(Duration.ofMinutes(2), Duration.ofMinutes(2)));

            worker.run();
            assertThat(outcomeOf(change)).isEqualTo(new Outcome("PENDING", null, null));

            // Instead of waiting two minutes.
            jdbc.sql("UPDATE device_change SET created_at = now() - interval '3 minutes' WHERE bulk_update_id = :id")
                    .param("id", change.bulkUpdateId())
                    .update();
            worker.run();
            assertThat(outcomeOf(change)).isEqualTo(new Outcome("FAILED", null, "GATEWAY_UNAVAILABLE"));
        }
    }

    /** A fast device can answer before we have stored the command id that send() returned. */
    @Test
    void anAnswerThatArrivesBeforeItsCommandIdIsStoredStillCounts() {
        PendingChange change = insertPendingChange("3469324");

        repository.insertAck(new DeviceAck("early", change.serialNumber(), change.settingKey(), AckStatus.APPLIED,
                "POWER_SAVE", null, Instant.now()));
        repository.applyAnswers();
        assertThat(outcomeOf(change)).isEqualTo(new Outcome("PENDING", null, null));

        repository.markSent(change, "early");
        repository.applyAnswers();
        assertThat(outcomeOf(change)).isEqualTo(new Outcome("APPLIED", "POWER_SAVE", null));
    }

    private PendingChange insertPendingChange(String serialNumber) {
        long id = repository.insertUpdate("acc_nordbyg", "operatingMode", "POWER_SAVE");
        repository.insertPending(id, serialNumber, "operatingMode", "ALWAYS_ON", "POWER_SAVE");
        return new PendingChange(id, serialNumber, "operatingMode", "POWER_SAVE");
    }

    private Outcome outcomeOf(PendingChange change) {
        return jdbc.sql("SELECT state, reported_value, reason FROM device_change WHERE bulk_update_id = :id")
                .param("id", change.bulkUpdateId())
                .query(Outcome.class)
                .single();
    }

    private record Outcome(String state, String reportedValue, String reason) {
    }
}
