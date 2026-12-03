package com.evpnc.consent.registry.decision;

import com.evpnc.consent.registry.persistence.JdbcTimeMapper;
import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JDBC {@link DecisionAuditRepository} maintaining per-tenant SHA-256 hash chains
 * inside each tenant's PostgreSQL schema.
 */
@Repository
public class JdbcDecisionAuditRepository implements DecisionAuditRepository {

    private final SpringDataDecisionAuditRepository repository;
    private final JdbcAggregateTemplate aggregateTemplate;
    private final TenantSchemaExecutor schemaExecutor;
    private final ConcurrentMap<TenantId, Object> tenantLocks = new ConcurrentHashMap<>();

    public JdbcDecisionAuditRepository(
            SpringDataDecisionAuditRepository repository,
            JdbcAggregateTemplate aggregateTemplate,
            TenantSchemaExecutor schemaExecutor) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.aggregateTemplate = Objects.requireNonNull(aggregateTemplate, "aggregateTemplate must not be null");
        this.schemaExecutor = Objects.requireNonNull(schemaExecutor, "schemaExecutor must not be null");
    }

    @Override
    public DecisionAuditRecord append(TenantId tenantId, DecisionResult decision) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(decision, "decision must not be null");
        Object lock = tenantLocks.computeIfAbsent(tenantId, ignored -> new Object());
        synchronized (lock) {
            return schemaExecutor.executeInTenantSchema(tenantId, () -> {
                Optional<DecisionAuditEntity> latest = repository.findTopByOrderBySequenceNumberDesc();
                long sequenceNumber = latest.map(entry -> entry.sequenceNumber() + 1L).orElse(1L);
                String prevHash = latest.map(DecisionAuditEntity::recordHash).orElse(GENESIS_PREV_HASH);

                String payloadCanonical = String.join(
                        "|",
                        decision.decisionId().toString(),
                        decision.tenantId(),
                        decision.driverRef(),
                        decision.hubId(),
                        decision.purposeCode(),
                        decision.outcome().name(),
                        decision.reasonCode().name(),
                        String.valueOf(decision.grantId()),
                        String.valueOf(decision.safeguardId()));
                String payloadDigest = sha256Hex(payloadCanonical);
                String chainInput = String.join(
                        "|",
                        tenantId.value(),
                        Long.toString(sequenceNumber),
                        decision.decisionId().toString(),
                        decision.outcome().name(),
                        decision.reasonCode().name(),
                        decision.evaluatedAt().toString(),
                        payloadDigest,
                        prevHash);
                String recordHash = sha256Hex(chainInput);

                UUID auditRecordId = UUID.randomUUID();
                DecisionAuditEntity entity = new DecisionAuditEntity(
                        auditRecordId,
                        sequenceNumber,
                        decision.decisionId(),
                        decision.driverRef(),
                        decision.hubId(),
                        decision.purposeCode(),
                        decision.outcome().name(),
                        decision.reasonCode().name(),
                        decision.grantId(),
                        decision.safeguardId(),
                        JdbcTimeMapper.toOffsetDateTime(decision.evaluatedAt()),
                        payloadDigest,
                        prevHash,
                        recordHash,
                        decision.correlationId());
                aggregateTemplate.insert(entity);
                return toDomain(tenantId, entity);
            });
        }
    }

    @Override
    public List<DecisionAuditRecord> findByTenant(TenantId tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> repository.findAllByOrderBySequenceNumberAsc().stream()
                        .map(entity -> toDomain(tenantId, entity))
                        .toList());
    }

    private static DecisionAuditRecord toDomain(TenantId tenantId, DecisionAuditEntity entity) {
        return new DecisionAuditRecord(
                entity.auditRecordId(),
                tenantId.value(),
                entity.sequenceNumber(),
                entity.decisionId(),
                entity.driverRef(),
                entity.hubId(),
                entity.purposeCode(),
                DecisionOutcome.valueOf(entity.outcome()),
                DecisionReasonCode.valueOf(entity.reasonCode()),
                entity.grantId(),
                entity.safeguardId(),
                JdbcTimeMapper.toInstant(entity.occurredAt()),
                entity.payloadDigestSha256(),
                entity.prevHash(),
                entity.recordHash(),
                entity.correlationId());
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }
}
