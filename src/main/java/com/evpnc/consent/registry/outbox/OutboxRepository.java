package com.evpnc.consent.registry.outbox;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Persistence port for transactional outbox staging, HoL claiming, fencing, and queries.
 */
public interface OutboxRepository {

    boolean insertIdempotent(OutboxEvent event);

    List<OutboxEvent> claimBatch(
            List<String> producers, int batchSize, Duration leaseDuration, String workerId, String claimToken);

    boolean markPublished(UUID outboxId, String claimToken, int kafkaPartition, long kafkaOffset, Instant publishedAt);

    boolean markFailed(UUID outboxId, String claimToken, String errorMessage, Instant nextAttemptAt);

    boolean releaseUnattemptedToPending(UUID outboxId, String claimToken, Instant nextAttemptAt);

    int recoverInterruptedInFlight(List<String> producers, String workerId);

    List<OutboxEvent> findEvents(
            String tenantId, List<String> producers, String topic, List<OutboxStatus> statuses,
            UUID aggregateId, String driverRef, int limit);

    OutboxStatusSummary getStatusSummary(
            String tenantId, List<String> producers, UUID aggregateId, String driverRef);

    record OutboxStatusSummary(
            long pendingCount, long inFlightCount, long failedCount,
            long deadLetterCount, long publishedCount, long unpublishedCount) {
    }
}
