package com.trackunit.devicecase.bulkupdate;

import com.trackunit.devicecase.gateway.DeviceGateway;
import com.trackunit.devicecase.gateway.GatewayUnavailableException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Moves device changes from PENDING to their final state. All its work is in the database, so it survives a restart. */
@Component
class BulkUpdateWorker {

    private final BulkUpdateRepository repository;
    private final DeviceGateway gateway;
    private final BulkUpdateProperties properties;

    BulkUpdateWorker(BulkUpdateRepository repository, DeviceGateway gateway, BulkUpdateProperties properties) {
        this.repository = repository;
        this.gateway = gateway;
        this.properties = properties;
    }

    /**
     * The delay counts from the end of the previous run, so runs never overlap.
     * Answers go before timeouts, so an answer we already have is never reported as a timeout.
     */
    @Scheduled(initialDelayString = "${bulk-update.worker-interval}",
            fixedDelayString = "${bulk-update.worker-interval}")
    void run() {
        repository.applyAnswers();
        repository.timeOutUnanswered(properties.answerTimeout());
        sendPending();
    }

    private void sendPending() {
        for (PendingChange change : repository.findPending()) {
            try {
                String commandId = gateway.send(change.serialNumber(), change.settingKey(), change.requestedValue());
                // A crash right here means the change is sent again after a restart. Setting a value twice is harmless.
                repository.markSent(change, commandId);
            } catch (GatewayUnavailableException e) {
                // Nothing was sent. The change stays PENDING for the next run, unless it has waited too long.
                repository.failIfOlderThan(change, properties.sendLimit());
            }
        }
    }
}
