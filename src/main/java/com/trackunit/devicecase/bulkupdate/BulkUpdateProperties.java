package com.trackunit.devicecase.bulkupdate;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The time limits, with their defaults in application.yaml. The worker interval is not here, because
 * {@code @Scheduled} reads it directly.
 *
 * @param answerTimeout how long a device has to answer
 * @param sendLimit     how long to keep trying to send while the gateway is unavailable
 */
@ConfigurationProperties("bulk-update")
record BulkUpdateProperties(Duration answerTimeout, Duration sendLimit) {
}
