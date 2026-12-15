package com.evpnc.consent.registry.audit;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Coordinates tamper-evident hash-chained audit logging, daily WORM anchoring, chain integrity
 * verification, and DPO-scoped audit queries (K-09, T-RC-12, RC-AUD-001/002).
 */
@Service
public class AuditTrailService {

    private final AuditTrailRepository repository;
    private final TenantScopeService tenantScopeService;
    private final Clock clock;
    private final boolean auditEnabled;
    private final boolean wormAnchoringEnabled;
    private final long retentionDays;
    private final String wormUriPrefix;
    private final int maxQueryPageSize;
    private final int maxVerifyBatch;
    private final int maxAnchorsWindow;
    private final Counter eventAppendedCounter;
    private final Counter wormAnchoredCounter;
    private final Counter chainVerifiedCounter;

    @Autowired
    public AuditTrailService(
            AuditTrailRepository repository,
            TenantScopeService tenantScopeService,
            Clock clock,
            Optional<MeterRegistry> meterRegistry,
            @Value("${registry.audit.enabled:true}") boolean auditEnabled,
            @Value("${registry.audit.worm-anchoring-enabled:true}") boolean wormAnchoringEnabled,
            @Value("${registry.audit.retention-days:3650}") long retentionDays,
            @Value("${registry.audit.worm-uri-prefix:s3://evpnc-consent-worm-audit}") String wormUriPrefix,
            @Value("${registry.audit.max-query-page-size:100}") int maxQueryPageSize,
            @Value("${registry.audit.max-verify-batch:500}") int maxVerifyBatch,
            @Value("${registry.audit.max-anchors-window:90}") int maxAnchorsWindow) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.tenantScopeService = Objects.requireNonNull(
                tenantScopeService, "tenantScopeService must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.auditEnabled = auditEnabled;
        this.wormAnchoringEnabled = wormAnchoringEnabled;
        this.retentionDays = Math.max(1L, retentionDays);
        this.wormUriPrefix = (wormUriPrefix == null || wormUriPrefix.isBlank())
                ? "s3://evpnc-consent-worm-audit"
                : wormUriPrefix.trim();
        this.maxQueryPageSize = Math.max(1, maxQueryPageSize);
        this.maxVerifyBatch = Math.max(1, maxVerifyBatch);
        this.maxAnchorsWindow = Math.max(1, maxAnchorsWindow);
        this.eventAppendedCounter = (meterRegistry != null && meterRegistry.isPresent())
                ? Counter.builder("consent.audit.event.appended").register(meterRegistry.get())
                : null;
        this.wormAnchoredCounter = (meterRegistry != null && meterRegistry.isPresent())
                ? Counter.builder("consent.audit.worm.anchored").register(meterRegistry.get())
                : null;
        this.chainVerifiedCounter = (meterRegistry != null && meterRegistry.isPresent())
                ? Counter.builder("consent.audit.chain.verified").register(meterRegistry.get())
                : null;
    }

    public AuditEventRecord recordLifecycleEvent(
            TenantId tenantId,
            UUID eventId,
            String eventType,
            String aggregateType,
            String aggregateId,
            PrincipalContext principal,
            String subjectRef,
            Instant occurredAt,
            String outcome,
            String canonicalPayload,
            String correlationId) {
        if (!auditEnabled) {
            return null;
        }
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Instant ts = (occurredAt != null ? occurredAt : clock.instant()).truncatedTo(ChronoUnit.MICROS);
        Instant retentionUntil = ts.plus(Duration.ofDays(retentionDays));
        String actorType = resolveActorType(principal);
        String actorRef = principal != null && principal.principalId() != null && !principal.principalId().isBlank()
                ? principal.principalId()
                : "system";
        String safeCorrelationId = (correlationId == null || correlationId.isBlank())
                ? aggregateId
                : correlationId.trim();
        AuditEventRecord saved = repository.append(new AuditTrailRepository.AppendCommand(
                tenantId,
                eventId != null ? eventId : UUID.randomUUID(),
                eventType,
                aggregateType,
                aggregateId,
                actorType,
                actorRef,
                subjectRef,
                ts,
                outcome,
                canonicalPayload == null ? "" : canonicalPayload,
                retentionUntil,
                safeCorrelationId));
        if (eventAppendedCounter != null) {
            eventAppendedCounter.increment();
        }
        return saved;
    }

    public AuditTrailRepository.PagedAuditEvents queryEvents(
            TenantId tenantId,
            PrincipalContext principal,
            String subjectRef,
            String eventType,
            Integer page,
            Integer size) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        String effectiveSubject = subjectRef;
        if (principal.role() == PrincipalRole.DRIVER) {
            if (subjectRef == null || subjectRef.isBlank()) {
                throw new DomainException(
                        ErrorKind.FORBIDDEN,
                        "ROLE_NOT_AUTHORIZED",
                        "Driver principals cannot run tenant-wide DPO audit queries");
            }
            tenantScopeService.assertPrincipalCanActForDriver(principal, subjectRef);
            effectiveSubject = principal.principalId();
        }
        int safePage = page == null ? 0 : Math.max(0, page);
        int requestedSize = size == null ? maxQueryPageSize : Math.max(1, size);
        int boundedSize = Math.min(requestedSize, maxQueryPageSize);
        return repository.findPaged(tenantId, effectiveSubject, eventType, safePage, boundedSize);
    }

    @Transactional
    public AuditTrailRepository.AnchorResult anchorDailyWorm(
            TenantId tenantId,
            PrincipalContext principal,
            LocalDate anchorDate,
            String idempotencyKey) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        assertCanAuditManage(principal);
        if (!wormAnchoringEnabled) {
            throw new DomainException(
                    ErrorKind.CONFLICT,
                    "WORM_ANCHORING_DISABLED",
                    "Daily WORM anchoring is currently disabled");
        }
        LocalDate effectiveDate = anchorDate != null ? anchorDate : LocalDate.now(clock.withZone(ZoneOffset.UTC));
        AuditTrailRepository.AnchorResult result = repository.anchorDailyWorm(
                new AuditTrailRepository.AnchorCommand(
                        tenantId,
                        effectiveDate,
                        principal.principalId(),
                        wormUriPrefix,
                        idempotencyKey,
                        maxVerifyBatch,
                        clock.instant()));
        if (result.created() && wormAnchoredCounter != null) {
            wormAnchoredCounter.increment();
        }
        return result;
    }

    public ChainVerificationResult verifyChain(
            TenantId tenantId,
            PrincipalContext principal,
            Long afterSequence) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        assertCanAuditManage(principal);
        long cursor = afterSequence == null ? 0L : Math.max(0L, afterSequence);
        List<AuditEventRecord> batch = repository.findBatchAfterSequence(tenantId, cursor, maxVerifyBatch + 1);
        boolean hasMore = batch.size() > maxVerifyBatch;
        List<AuditEventRecord> inspected = hasMore ? batch.subList(0, maxVerifyBatch) : batch;

        String expectedPrev = cursor == 0L ? AuditTrailRepository.GENESIS_PREV_HASH : null;
        long expectedSeq = cursor + 1L;
        long verifiedCount = 0L;
        long anchoredCount = 0L;
        long latestSeq = cursor;
        String latestHash = null;

        for (AuditEventRecord record : inspected) {
            if (record.sequenceNumber() != expectedSeq) {
                return invalid(verifiedCount, anchoredCount, record.sequenceNumber(),
                        String.valueOf(expectedSeq), String.valueOf(record.sequenceNumber()),
                        "Sequence gap or out-of-order audit record");
            }
            if (expectedPrev != null && !expectedPrev.equals(record.prevHash())) {
                return invalid(verifiedCount, anchoredCount, record.sequenceNumber(),
                        expectedPrev, record.prevHash(), "Broken prevHash linkage");
            }
            String expectedRecordHash = JdbcAuditTrailRepository.computeRecordHash(
                    tenantId.value(),
                    record.sequenceNumber(),
                    record.eventId(),
                    record.eventType(),
                    record.aggregateType(),
                    record.aggregateId(),
                    record.actorType(),
                    record.actorRef(),
                    record.subjectRef(),
                    record.occurredAt(),
                    record.outcome(),
                    record.payloadDigestSha256(),
                    record.prevHash(),
                    record.retentionUntil(),
                    record.correlationId());
            if (!expectedRecordHash.equals(record.recordHash())) {
                return invalid(verifiedCount, anchoredCount, record.sequenceNumber(),
                        expectedRecordHash, record.recordHash(), "Audit recordHash SHA-256 mismatch");
            }
            if (!record.retentionUntil().isAfter(record.occurredAt())) {
                return invalid(verifiedCount, anchoredCount, record.sequenceNumber(),
                        "retentionUntil > occurredAt",
                        record.retentionUntil().toString(),
                        "Audit retentionUntil must be after occurredAt");
            }
            if (record.wormAnchor() != null) {
                anchoredCount++;
            }
            expectedPrev = record.recordHash();
            expectedSeq++;
            verifiedCount++;
            latestSeq = record.sequenceNumber();
            latestHash = record.recordHash();
        }
        if (chainVerifiedCounter != null) {
            chainVerifiedCounter.increment();
        }
        return new ChainVerificationResult(
                true,
                tenantId.value(),
                verifiedCount,
                anchoredCount,
                retentionDays,
                null,
                null,
                null,
                "SHA-256 audit chain verified",
                latestSeq,
                latestHash,
                hasMore);
    }

    public List<AuditWormAnchor> listAnchors(TenantId tenantId, PrincipalContext principal) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        assertCanAuditManage(principal);
        return repository.findRecentAnchors(tenantId, maxAnchorsWindow);
    }

    public AuditWormAnchor getAnchorByDate(TenantId tenantId, PrincipalContext principal, LocalDate anchorDate) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        assertCanAuditManage(principal);
        return repository.findAnchorByDate(tenantId, anchorDate)
                .orElseThrow(() -> new DomainException(
                        ErrorKind.NOT_FOUND,
                        "WORM_ANCHOR_NOT_FOUND",
                        "No daily WORM anchor found for date " + anchorDate));
    }

    private ChainVerificationResult invalid(
            long verifiedCount,
            long anchoredCount,
            long brokenSeq,
            String expectedHash,
            String actualHash,
            String detail) {
        if (chainVerifiedCounter != null) {
            chainVerifiedCounter.increment();
        }
        return new ChainVerificationResult(
                false,
                null,
                verifiedCount,
                anchoredCount,
                retentionDays,
                brokenSeq,
                expectedHash,
                actualHash,
                detail,
                verifiedCount,
                null,
                false);
    }

    private static void assertCanAuditManage(PrincipalContext principal) {
        if (principal.role() == PrincipalRole.DRIVER) {
            throw new DomainException(
                    ErrorKind.FORBIDDEN,
                    "ROLE_NOT_AUTHORIZED",
                    "Driver principals cannot perform DPO audit management or chain verification");
        }
    }

    private static String resolveActorType(PrincipalContext principal) {
        if (principal == null || principal.role() == null) {
            return "SYSTEM";
        }
        switch (principal.role()) {
            case DRIVER:
                return "DATA_SUBJECT";
            case DPO:
                return "DPO";
            case EMSP_SERVICE:
                return "EMSP_SERVICE";
            case EDEVLET_BRIDGE:
                return "EDEVLET_BRIDGE";
            default:
                return "SYSTEM";
        }
    }

    /**
     * Summary returned by {@code GET /api/v1/audit/verify}.
     */
    public record ChainVerificationResult(
            boolean valid,
            String tenantId,
            long verifiedCount,
            long anchoredCount,
            long retentionDays,
            Long brokenSequenceNumber,
            String expectedHash,
            String actualHash,
            String detail,
            long latestSequenceNumber,
            String latestRecordHash,
            boolean hasMore) {
    }
}
