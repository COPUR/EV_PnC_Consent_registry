package com.evpnc.consent.registry.audit;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Port for append-only hash-chained audit events and daily WORM anchors per tenant schema.
 */
public interface AuditTrailRepository {

    String GENESIS_PREV_HASH = "0".repeat(64);

    AuditEventRecord append(AppendCommand command);

    PagedAuditEvents findPaged(TenantId tenantId, String subjectRef, String eventType, int page, int size);

    List<AuditEventRecord> findBatchAfterSequence(TenantId tenantId, long afterSequence, int batchSize);

    AnchorResult anchorDailyWorm(AnchorCommand command);

    List<AuditWormAnchor> findRecentAnchors(TenantId tenantId, int maxResults);

    Optional<AuditWormAnchor> findAnchorByDate(TenantId tenantId, LocalDate anchorDate);

    /**
     * Command describing a single append-only audit event.
     */
    record AppendCommand(
            TenantId tenantId,
            UUID eventId,
            String eventType,
            String aggregateType,
            String aggregateId,
            String actorType,
            String actorRef,
            String subjectRef,
            Instant occurredAt,
            String outcome,
            String canonicalPayload,
            Instant retentionUntil,
            String correlationId) {
    }

    /**
     * Command describing an idempotent daily WORM anchor operation.
     */
    record AnchorCommand(
            TenantId tenantId,
            LocalDate anchorDate,
            String anchoredBy,
            String wormUriPrefix,
            String idempotencyKey,
            int maxAnchorBatch,
            Instant anchoredAt) {
    }

    /**
     * Result of anchoring a day's audit chain.
     */
    record AnchorResult(AuditWormAnchor anchor, boolean created) {
    }

    /**
     * Paginated audit query slice with explicit {@code hasMore} indicator.
     */
    record PagedAuditEvents(List<AuditEventRecord> events, int page, int pageSize, boolean hasMore) {
    }
}
