package com.evpnc.consent.registry.mandate;

import com.evpnc.consent.registry.persistence.JdbcJsonCodec;
import com.evpnc.consent.registry.persistence.JdbcTimeMapper;
import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JDBC persistence repository for family-local EV mandates, spend caps, kill switches,
 * idempotency entries, and MCP tool audit logs using DB row locks and sequences (CON-40).
 */
@Repository
public class JdbcMandateRepository {

    private final SpringDataAgentMandateRepository mandateRepo;
    private final SpringDataAgentKillSwitchRepository killSwitchRepo;
    private final SpringDataMandateSpendLedgerRepository ledgerRepo;
    private final SpringDataMandateIdempotencyRepository idempotencyRepo;
    private final SpringDataMcpToolAuditRepository auditRepo;
    private final JdbcAggregateTemplate aggregateTemplate;
    private final TenantSchemaExecutor schemaExecutor;
    private final JdbcJsonCodec jsonCodec;

    public JdbcMandateRepository(SpringDataAgentMandateRepository mandateRepo,
            SpringDataAgentKillSwitchRepository killSwitchRepo,
            SpringDataMandateSpendLedgerRepository ledgerRepo,
            SpringDataMandateIdempotencyRepository idempotencyRepo,
            SpringDataMcpToolAuditRepository auditRepo,
            JdbcAggregateTemplate aggregateTemplate, TenantSchemaExecutor schemaExecutor, JdbcJsonCodec jsonCodec) {
        this.mandateRepo = mandateRepo;
        this.killSwitchRepo = killSwitchRepo;
        this.ledgerRepo = ledgerRepo;
        this.idempotencyRepo = idempotencyRepo;
        this.auditRepo = auditRepo;
        this.aggregateTemplate = aggregateTemplate;
        this.schemaExecutor = schemaExecutor;
        this.jsonCodec = jsonCodec;
    }

    public <T> T inMandateLock(TenantId tenantId, Supplier<T> action) {
        return schemaExecutor.executeInTenantSchemaLocked(tenantId, "mandate", action);
    }

    public void inTenantTransaction(TenantId tenantId, Runnable action) {
        schemaExecutor.executeInTenantSchemaVoid(tenantId, action);
    }

    public AgentMandate saveMandate(AgentMandate mandate) {
        return schemaExecutor.executeInTenantSchema(mandate.tenantId(), () -> {
            Optional<AgentMandateEntity> existing = mandateRepo.findById(mandate.mandateId());
            long seq = existing.map(AgentMandateEntity::createdSequence)
                    .orElseGet(() -> schemaExecutor.nextSequenceValue("seq_agent_mandates_created"));
            AgentMandateEntity entity = new AgentMandateEntity(mandate.mandateId(), mandate.agentId(),
                    mandate.driverRef(), mandate.vehicleId(), mandate.status().name(),
                    jsonCodec.writeStringSet(mandate.scopes()), mandate.perTxCapMinor(), mandate.dailyCapMinor(),
                    mandate.monthlyCapMinor(), mandate.currency(),
                    jsonCodec.writeStringSet(mandate.allowedCounterparties()),
                    JdbcTimeMapper.toOffsetDateTime(mandate.expiresAt()),
                    JdbcTimeMapper.toOffsetDateTime(mandate.revokedAt()), mandate.revocationReason(),
                    JdbcTimeMapper.toOffsetDateTime(mandate.createdAt()),
                    JdbcTimeMapper.toOffsetDateTime(mandate.updatedAt()), seq);
            if (existing.isPresent()) {
                aggregateTemplate.update(entity);
            } else {
                aggregateTemplate.insert(entity);
            }
            return mandate;
        });
    }

    public Optional<AgentMandate> findMandate(TenantId tenantId, UUID mandateId) {
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> mandateRepo.findById(mandateId).map(e -> toDomain(tenantId, e)));
    }

    public List<AgentMandate> findMandatesByDriver(TenantId tenantId, String driverRef, Pageable pageable) {
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> mandateRepo.findByDriverRefOrderByCreatedSequenceDesc(driverRef, pageable)
                        .stream()
                        .map(e -> toDomain(tenantId, e))
                        .toList());
    }

    public boolean isKillSwitchEnabled(TenantId tenantId, String agentId) {
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> killSwitchRepo.findById(agentId).map(AgentKillSwitchEntity::enabled).orElse(false));
    }

    public AgentKillSwitchEntity saveKillSwitch(
            TenantId tenantId, String agentId, boolean enabled, String reason, Instant now) {
        return schemaExecutor.executeInTenantSchema(tenantId, () -> {
            AgentKillSwitchEntity entity = new AgentKillSwitchEntity(
                    agentId, enabled, reason, JdbcTimeMapper.toOffsetDateTime(now));
            if (killSwitchRepo.existsById(agentId)) {
                aggregateTemplate.update(entity);
            } else {
                aggregateTemplate.insert(entity);
            }
            return entity;
        });
    }

    public long getVehiclePeriodSpent(TenantId tenantId, String vehicleId, String periodKey) {
        String key = "VEH:" + vehicleId + ":" + periodKey;
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> ledgerRepo.findByLedgerKey(key).map(MandateSpendLedgerEntity::spentMinor).orElse(0L));
    }

    public void addVehiclePeriodSpent(
            TenantId tenantId, UUID mandateId, String vehicleId, String periodKey, long delta, Instant now) {
        schemaExecutor.executeInTenantSchemaVoid(tenantId, () -> {
            String key = "VEH:" + vehicleId + ":" + periodKey;
            Optional<MandateSpendLedgerEntity> existing = ledgerRepo.findByLedgerKey(key);
            long updated = existing.map(MandateSpendLedgerEntity::spentMinor).orElse(0L) + delta;
            MandateSpendLedgerEntity entity = new MandateSpendLedgerEntity(
                    key, mandateId, vehicleId, periodKey, updated, JdbcTimeMapper.toOffsetDateTime(now));
            if (existing.isPresent()) {
                aggregateTemplate.update(entity);
            } else {
                aggregateTemplate.insert(entity);
            }
        });
    }

    public Optional<MandateIdempotencyEntity> findIdempotency(TenantId tenantId, String scopedKey) {
        return schemaExecutor.executeInTenantSchema(tenantId, () -> idempotencyRepo.findById(scopedKey));
    }

    public void saveIdempotency(
            TenantId tenantId, String scopedKey, String fingerprint, UUID mandateId, String responseJson) {
        schemaExecutor.executeInTenantSchemaVoid(tenantId, () -> {
            if (!idempotencyRepo.existsById(scopedKey)) {
                aggregateTemplate.insert(
                        new MandateIdempotencyEntity(scopedKey, fingerprint, mandateId, responseJson));
            }
        });
    }

    public void saveAudit(TenantId tenantId, McpToolAuditRecord rec) {
        schemaExecutor.executeInTenantSchemaVoid(tenantId, () -> {
            long seq = schemaExecutor.nextSequenceValue("seq_mcp_tool_audit_created");
            aggregateTemplate.insert(new McpToolAuditEntity(rec.auditId(), rec.mandateId(), rec.agentId(),
                    rec.toolName(), rec.outcome().name(), rec.reasonCode(), rec.consentId(), rec.counterpartyId(),
                    rec.amountMinor(), rec.dryRun(), rec.traceparent(),
                    JdbcTimeMapper.toOffsetDateTime(rec.occurredAt()), seq));
        });
    }

    public List<McpToolAuditRecord> findAuditByTenant(TenantId tenantId) {
        return schemaExecutor.executeInTenantSchema(tenantId, () -> auditRepo.findAllByOrderByCreatedSequenceDesc()
                .stream().map(e -> new McpToolAuditRecord(e.auditId(), e.mandateId(), e.agentId(), e.toolName(),
                        McpToolDecisionOutcome.valueOf(e.outcome()), e.reasonCode(), e.consentId(), e.counterpartyId(),
                        e.amountMinor(), e.dryRun(), e.traceparent(), JdbcTimeMapper.toInstant(e.occurredAt())))
                .toList());
    }

    private AgentMandate toDomain(TenantId tenantId, AgentMandateEntity e) {
        return new AgentMandate(e.mandateId(), tenantId, e.agentId(), e.driverRef(), e.vehicleId(),
                MandateStatus.valueOf(e.status()), jsonCodec.readStringSet(e.scopesJson()), e.perTxCapMinor(),
                e.dailyCapMinor(), e.monthlyCapMinor(), e.currency(),
                jsonCodec.readStringSet(e.allowedCounterpartiesJson()), JdbcTimeMapper.toInstant(e.expiresAt()),
                JdbcTimeMapper.toInstant(e.revokedAt()), e.revocationReason(),
                JdbcTimeMapper.toInstant(e.createdAt()), JdbcTimeMapper.toInstant(e.updatedAt()));
    }
}
