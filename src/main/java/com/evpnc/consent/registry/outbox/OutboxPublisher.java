package com.evpnc.consent.registry.outbox;

import java.util.Optional;
import java.util.UUID;

/**
 * Port for publishing outbox events to Kafka and checking broker tail commits during recovery.
 */
public interface OutboxPublisher {

    PublishReceipt publish(OutboxEvent event);

    Optional<PublishReceipt> findPublishedEvent(String topic, String partitionKey, UUID eventId);

    void resetSession();

    record PublishReceipt(int partition, long offset) {
    }

    class OutboxPublishException extends RuntimeException {
        private final boolean brokerRetriable;

        public OutboxPublishException(String message, boolean brokerRetriable) {
            super(message);
            this.brokerRetriable = brokerRetriable;
        }

        public OutboxPublishException(String message, Throwable cause, boolean brokerRetriable) {
            super(message, cause);
            this.brokerRetriable = brokerRetriable;
        }

        public boolean isBrokerRetriable() {
            return brokerRetriable;
        }
    }
}
