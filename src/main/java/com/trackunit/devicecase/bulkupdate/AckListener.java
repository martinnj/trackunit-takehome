package com.trackunit.devicecase.bulkupdate;

import com.trackunit.devicecase.gateway.DeviceGateway;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

/**
 * Stores the answers of devices. The worker decides what they mean.
 *
 * <p>It does nothing else, because it runs on the gateway's threads, several at once. An answer can also arrive before
 * the worker has stored its command id, so there may be nothing to match it with yet.
 */
@Component
class AckListener {

    private final DeviceGateway gateway;
    private final BulkUpdateRepository repository;

    AckListener(DeviceGateway gateway, BulkUpdateRepository repository) {
        this.gateway = gateway;
        this.repository = repository;
    }

    /** Runs while the application starts. Scheduled methods start after that, so no answer is missed. */
    @PostConstruct
    void register() {
        gateway.onAck(repository::insertAck);
    }
}
