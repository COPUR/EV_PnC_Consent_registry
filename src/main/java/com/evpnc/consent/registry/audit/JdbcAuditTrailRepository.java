package com.evpnc.consent.registry.audit;

import com.evpnc.consent.registry.persistence.JdbcTimeMapper;
import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JDBC {@link AuditTrailRepository} enforcing cross-pod {@code FOR UPDATE} chain
 * sequencing, daily WORM root-hash anchoring, and bounded slice/keyset reads per tenant schema.
 */
@Repository
public class JdbcAuditTrailRepository implements AuditTrailRepository {

    private static final DateTimeFormatter HASH_TIMESTAMP_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC);

    private final SpringDataAuditEventRepository eventRepository;
    private final SpringDataAuditWormAnchorRepository anchorRepository;
    private final SpringDataAuditAnchorIdempotencyRepository idempotencyRepository;
    private final JdbcAggregateTemplate aggregateTemplate;
    private final JdbcTemplate jdbcTemplate;
    private final TenantSchemaExecutor schemaExecutor;

    public JdbcAuditTrailRepository(
            SpringDataAuditEventRepository eventRepository,
            SpringDataAuditWormAnchorRepository anchorRepository,
            SpringDataAuditAnchorIdempotencyRepository idempotencyRepository,
            JdbcAggregateTemplate aggregateTemplate,
            JdbcTemplate jdbcTemplate,
            TenantSchemaExecutor schemaExecutor) {
        this.eventRepository = Objects.requireNonNull(eventRepository, "eventRepository must not be null");
        this.anchorRepository = Objects.requireNonNull(anchorRepository, "anchorRepository must not be null");
        this.idempotencyRepository = Objects.requireNonNull(
                idempotencyRepository, "idempotencyRepository must not be null");
        this.aggregateTemplate = Objects.requireNonNull(aggregateTemplate, "aggregateTemplate must not be null");
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.schemaExecutor = Objects.requireNonNull(schemaExecutor, "schemaExecutor must not be null");
    }

    @Override
    public AuditEventRecord append(AppendCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        Instant occurredAt = command.occurredAt().truncatedTo(ChronoUnit.MICROS);
        Instant recordedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant retentionUntil = command.retentionUntil().truncatedTo(ChronoUnit.MICROS);
        String payloadDigest = sha256Hex(command.canonicalPayload());

        String actorRef = command.actorRef();
        String subjectRef = command.subjectRef();
        String correlationId = command.correlationId();
        return schemaExecutor.executeInTenantSchemaLocked(command.tenantId(), "audit_trail", () -> {
            Optional<AuditEventEntity> latest = eventRepository.findTopByOrderBySequenceNumberDesc();
            long sequenceNumber = latest.map(e -> e.sequenceNumber() + 1L).orElse(1L);
            String prevHash = latest.map(AuditEventEntity::recordHash).orElse(GENESIS_PREV_HASH);
            String recordHash = computeRecordHash(
                    command.tenantId().value(),
                    sequenceNumber,
                    command.eventId(),
                    command.eventType(),
                    command.aggregateType(),
                    command.aggregateId(),
                    command.actorType(),
                    actorRef,
                    subjectRef,
                    occurredAt,
                    command.outcome(),
                    payloadDigest,
                    prevHash,
                    retentionUntil,
                    correlationId);

            AuditEventEntity entity = new AuditEventEntity(
                    UUID.randomUUID(),
                    sequenceNumber,
                    command.eventId(),
                    command.eventType(),
                    command.aggregateType(),
                    command.aggregateId(),
                    command.actorType(),
                    command.actorRef(),
                    command.subjectRef(),
                    JdbcTimeMapper.toOffsetDateTime(occurredAt),
                    JdbcTimeMapper.toOffsetDateTime(recordedAt),
                    command.outcome(),
                    payloadDigest,
                    AuditEventRecord.HASH_ALGORITHM,
                    prevHash,
                    recordHash,
                    JdbcTimeMapper.toOffsetDateTime(retentionUntil),
                    command.correlationId(),
                    null,
                    null,
                    null,
                    null);
            aggregateTemplate.insert(entity);
            return toDomain(command.tenantId(), entity);
        });
    }

    @Override
    public PagedAuditEvents findPaged(
            TenantId tenantId,
            String subjectRef,
            String eventType,
            int page,
            int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, size);
        String normSubject = (subjectRef == null || subjectRef.isBlank()) ? null : subjectRef.trim();
        String normType = (eventType == null || eventType.isBlank())
                ? null
                : eventType.trim().toUpperCase(Locale.ROOT);
        PageRequest pageable = PageRequest.of(safePage, safeSize);
        return schemaExecutor.executeInTenantSchema(tenantId, () -> {
            Slice<AuditEventEntity> slice;
            if (normSubject != null && normType != null) {
                slice = eventRepository.findBySubjectRefAndEventTypeOrderBySequenceNumberDesc(
                        normSubject, normType, pageable);
            } else if (normSubject != null) {
                slice = eventRepository.findBySubjectRefOrderBySequenceNumberDesc(normSubject, pageable);
            } else if (normType != null) {
                slice = eventRepository.findByEventTypeOrderBySequenceNumberDesc(normType, pageable);
            } else {
                slice = eventRepository.findByOrderBySequenceNumberDesc(pageable);
            }
            List<AuditEventRecord> items = slice.getContent().stream()
                    .map(entity -> toDomain(tenantId, entity))
                    .toList();
            return new PagedAuditEvents(items, safePage, safeSize, slice.hasNext());
        });
    }

    @Override
    public List<AuditEventRecord> findBatchAfterSequence(TenantId tenantId, long afterSequence, int batchSize) {
        int safeBatch = Math.max(1, batchSize);
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> eventRepository.findBySequenceNumberGreaterThanOrderBySequenceNumberAsc(
                                afterSequence, PageRequest.of(0, safeBatch)).stream()
                        .map(entity -> toDomain(tenantId, entity))
                        .toList());
    }

    @Override
    public AnchorResult anchorDailyWorm(AnchorCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        LocalDate date = command.anchorDate();
        Instant anchoredAt = command.anchoredAt().truncatedTo(ChronoUnit.MICROS);
        String normKey = (command.idempotencyKey() == null || command.idempotencyKey().isBlank())
                ? null
                : command.idempotencyKey().trim();
        String fingerprint = command.tenantId().value() + "|" + date;

        return schemaExecutor.executeInTenantSchemaLocked(command.tenantId(), "audit_worm_anchor", () -> {
            if (normKey != null) {
                Optional<AuditAnchorIdempotencyEntity> idem =
                        idempotencyRepository.findById("ANCHOR:" + normKey);
                if (idem.isPresent()) {
                    if (!idem.get().fingerprint().equals(fingerprint)) {
                        throw new DomainException(
                                ErrorKind.CONFLICT,
                                "IDEMPOTENCY_CONFLICT",
                                "Idempotency-Key already used with a different WORM anchor date");
                    }
                    AuditWormAnchor existing = anchorRepository.findById(idem.get().anchorDate())
                            .map(entity -> toAnchorDomain(command.tenantId(), entity))
                            .orElseThrow(() -> new DomainException(
                                    ErrorKind.NOT_FOUND,
                                    "WORM_ANCHOR_NOT_FOUND",
                                    "Anchored daily record not found for date " + idem.get().anchorDate()));
                    return new AnchorResult(existing, false);
                }
            }

            OffsetDateTime start = date.atStartOfDay(ZoneOffset.UTC).toOffsetDateTime();
            OffsetDateTime end = date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toOffsetDateTime();
            List<AuditEventEntity> dayEvents = eventRepository
                    .findByOccurredAtGreaterThanEqualAndOccurredAtLessThanOrderBySequenceNumberAsc(
                            start, end, PageRequest.of(0, Math.max(1, command.maxAnchorBatch())));
            if (dayEvents.isEmpty()) {
                throw new DomainException(
                        ErrorKind.CONFLICT,
                        "NO_AUDIT_EVENTS_FOR_DATE",
                        "No audit events exist for tenant on " + date);
            }

            String dailyRootHash = computeDailyRootHash(command.tenantId().value(), date, dayEvents);
            Optional<AuditWormAnchorEntity> existingAnchor = anchorRepository.findById(date);
            if (existingAnchor.isPresent()) {
                AuditWormAnchorEntity prev = existingAnchor.get();
                if (prev.dailyRootHash().equals(dailyRootHash)
                        && prev.anchoredRecordCount() == dayEvents.size()) {
                    return new AnchorResult(toAnchorDomain(command.tenantId(), prev), false);
                }
                throw new DomainException(
                        ErrorKind.CONFLICT,
                        "ANCHOR_ALREADY_EXISTS",
                        "Daily WORM anchor already sealed for date " + date + " with different record digest");
            }

            String prefix = command.wormUriPrefix().endsWith("/")
                    ? command.wormUriPrefix().substring(0, command.wormUriPrefix().length() - 1)
                    : command.wormUriPrefix();
            String objectUri = prefix + "/" + command.tenantId().value() + "/" + date
                    + "/" + dailyRootHash + ".json";
            long firstSeq = dayEvents.get(0).sequenceNumber();
            long lastSeq = dayEvents.get(dayEvents.size() - 1).sequenceNumber();
            OffsetDateTime anchoredTs = JdbcTimeMapper.toOffsetDateTime(anchoredAt);

            AuditWormAnchorEntity entity = new AuditWormAnchorEntity(
                    date,
                    UUID.randomUUID(),
                    dailyRootHash,
                    objectUri,
                    dayEvents.size(),
                    firstSeq,
                    lastSeq,
                    command.anchoredBy(),
                    anchoredTs);
            aggregateTemplate.insert(entity);

            jdbcTemplate.update(
                    "UPDATE audit_events SET worm_anchor_date = ?, worm_daily_root_hash = ?, "
                            + "worm_object_uri = ?, worm_anchored_at = ? "
                            + "WHERE sequence_number >= ? AND sequence_number <= ? "
                            + "AND occurred_at >= ? AND occurred_at < ? AND worm_anchor_date IS NULL",
                    date, dailyRootHash, objectUri, anchoredTs, firstSeq, lastSeq, start, end);

            if (normKey != null) {
                aggregateTemplate.insert(new AuditAnchorIdempotencyEntity("ANCHOR:" + normKey, fingerprint, date));
            }
            return new AnchorResult(toAnchorDomain(command.tenantId(), entity), true);
        });
    }

    @Override
    public List<AuditWormAnchor> findRecentAnchors(TenantId tenantId, int maxResults) {
        int safeMax = Math.max(1, maxResults);
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> anchorRepository.findByOrderByAnchorDateDesc(PageRequest.of(0, safeMax)).stream()
                        .map(entity -> toAnchorDomain(tenantId, entity))
                        .toList());
    }

    @Override
    public Optional<AuditWormAnchor> findAnchorByDate(TenantId tenantId, LocalDate anchorDate) {
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> anchorRepository.findById(anchorDate).map(entity -> toAnchorDomain(tenantId, entity)));
    }

    public static String computeRecordHash(
            String tenantId,
            long sequenceNumber,
            UUID eventId,
            String eventType,
            String aggregateType,
            String aggregateId,
            String actorType,
            String actorRef,
            String subjectRef,
            Instant occurredAt,
            String outcome,
            String payloadDigestSha256,
            String prevHash,
            Instant retentionUntil,
            String correlationId) {
        String canonical = String.join(
                "|",
                tenantId,
                Long.toString(sequenceNumber),
                eventId.toString(),
                eventType,
                aggregateType,
                aggregateId,
                actorType,
                actorRef == null ? "" : actorRef,
                subjectRef == null ? "" : subjectRef,
                HASH_TIMESTAMP_FORMAT.format(occurredAt.truncatedTo(ChronoUnit.MICROS)),
                outcome,
                payloadDigestSha256,
                prevHash,
                HASH_TIMESTAMP_FORMAT.format(retentionUntil.truncatedTo(ChronoUnit.MICROS)),
                correlationId == null ? "" : correlationId);
        return sha256Hex(canonical);
    }

    private static String computeDailyRootHash(
            String tenantId,
            LocalDate anchorDate,
            List<AuditEventEntity> dayEvents) {
        String running = sha256Hex(tenantId + "|" + anchorDate + "|" + dayEvents.size());
        for (AuditEventEntity entry : dayEvents) {
            running = sha256Hex(running + "|" + entry.sequenceNumber() + "|" + entry.recordHash());
        }
        return running;
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    private static AuditEventRecord toDomain(TenantId tenantId, AuditEventEntity entity) {
        AuditEventRecord.WormAnchor anchor = entity.wormAnchorDate() == null
                ? null
                : new AuditEventRecord.WormAnchor(
                        entity.wormAnchorDate(),
                        entity.wormDailyRootHash(),
                        entity.wormObjectUri(),
                        JdbcTimeMapper.toInstant(entity.wormAnchoredAt()));
        return new AuditEventRecord(
                AuditEventRecord.SCHEMA_VERSION,
                entity.auditRecordId(),
                tenantId.value(),
                entity.sequenceNumber(),
                entity.eventId(),
                entity.eventType(),
                entity.aggregateType(),
                entity.aggregateId(),
                entity.actorType(),
                entity.actorRef(),
                entity.subjectRef(),
                JdbcTimeMapper.toInstant(entity.occurredAt()),
                JdbcTimeMapper.toInstant(entity.recordedAt()),
                entity.outcome(),
                entity.payloadDigestSha256(),
                entity.hashAlgorithm(),
                entity.prevHash(),
                entity.recordHash(),
                anchor,
                JdbcTimeMapper.toInstant(entity.retentionUntil()),
                entity.correlationId());
    }

    private static AuditWormAnchor toAnchorDomain(TenantId tenantId, AuditWormAnchorEntity entity) {
        return new AuditWormAnchor(
                entity.anchorId(),
                tenantId.value(),
                entity.anchorDate(),
                entity.dailyRootHash(),
                entity.wormObjectUri(),
                entity.anchoredRecordCount(),
                entity.firstSequenceNumber(),
                entity.lastSequenceNumber(),
                entity.anchoredBy(),
                JdbcTimeMapper.toInstant(entity.anchoredAt()));
    }
}
