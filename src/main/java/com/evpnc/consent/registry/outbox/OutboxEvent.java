package com.evpnc.consent.registry.outbox;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Immutable representation of one row in {@code public.consent_outbox_events}. */
public record OutboxEvent(UUID outboxId, long sequenceNo, String producerService, String tenantId,
        String aggregateType, UUID aggregateId, long aggregateVersion, String driverRef, UUID eventId,
        String eventType, String topic, String partitionKey, String payloadJson, String headersJson,
        String correlationId, String traceparent, OutboxStatus status, String workerId, String claimToken,
        Instant claimedAt, Instant leaseExpiresAt, int attempts, int maxAttempts, Instant nextAttemptAt,
        Instant publishedAt, Integer kafkaPartition, Long kafkaOffset, String lastError,
        Instant createdAt, Instant updatedAt) {

    public OutboxEvent {
        Objects.requireNonNull(outboxId, "outboxId");
        requireText(producerService, "producerService");
        requireText(tenantId, "tenantId");
        requireText(aggregateType, "aggregateType");
        Objects.requireNonNull(aggregateId, "aggregateId");
        if (aggregateVersion < 1L || attempts < 0 || maxAttempts < 0) {
            throw new IllegalArgumentException("Invalid version or attempt counters");
        }
        Objects.requireNonNull(eventId, "eventId");
        requireText(eventType, "eventType");
        requireText(topic, "topic");
        requireText(partitionKey, "partitionKey");
        Objects.requireNonNull(payloadJson, "payloadJson");
        Objects.requireNonNull(headersJson, "headersJson");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(nextAttemptAt, "nextAttemptAt");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }

    public static OutboxEvent pending(String producerService, String tenantId, String aggregateType, UUID aggregateId,
            long aggregateVersion, String driverRef, UUID eventId, String eventType, String topic, String partitionKey,
            String payloadJson, String headersJson, String correlationId, String traceparent,
            int maxAttempts, Instant createdAt) {
        return new OutboxEvent(UUID.randomUUID(), 0L, producerService, tenantId, aggregateType, aggregateId,
                aggregateVersion, driverRef, eventId, eventType, topic, partitionKey, payloadJson, headersJson,
                correlationId, traceparent, OutboxStatus.PENDING, null, null, null, null, 0, maxAttempts,
                createdAt, null, null, null, null, createdAt, createdAt);
    }

    public OutboxEvent transition(long newSeq, OutboxStatus nextStatus, String worker, String token, Instant claimTs,
            Instant leaseExp, int nextAttempts, Instant nextRetryAt, Instant pubAt, Integer part, Long offset,
            String err, Instant updAt) {
        return new OutboxEvent(outboxId, newSeq, producerService, tenantId, aggregateType, aggregateId,
                aggregateVersion, driverRef, eventId, eventType, topic, partitionKey, payloadJson, headersJson,
                correlationId, traceparent, nextStatus, worker, token, claimTs, leaseExp, nextAttempts,
                maxAttempts, nextRetryAt, pubAt, part, offset, err, createdAt, updAt);
    }

    private static void requireText(String v, String f) {
        if (v == null || v.isBlank()) { throw new IllegalArgumentException(f + " must not be blank"); }
    }
}
