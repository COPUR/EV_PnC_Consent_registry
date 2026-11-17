package com.evpnc.consent.registry.decision;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Repository;

/**
 * Thread-safe in-memory {@link DecisionAuditRepository} maintaining per-tenant SHA-256 hash chains.
 */
@Repository
public class InMemoryDecisionAuditRepository implements DecisionAuditRepository {

    public static final String GENESIS_PREV_HASH = "0".repeat(64);

    private final ConcurrentMap<TenantId, List<DecisionAuditRecord>> chainsByTenant = new ConcurrentHashMap<>();

    @Override
    public DecisionAuditRecord append(TenantId tenantId, DecisionResult decision) {
        List<DecisionAuditRecord> chain = chainsByTenant.computeIfAbsent(
                tenantId,
                ignored -> new ArrayList<>());
        synchronized (chain) {
            long sequenceNumber = chain.size() + 1L;
            String prevHash = chain.isEmpty()
                    ? GENESIS_PREV_HASH
                    : chain.get(chain.size() - 1).recordHash();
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
            DecisionAuditRecord record = new DecisionAuditRecord(
                    UUID.randomUUID(),
                    tenantId.value(),
                    sequenceNumber,
                    decision.decisionId(),
                    decision.driverRef(),
                    decision.hubId(),
                    decision.purposeCode(),
                    decision.outcome(),
                    decision.reasonCode(),
                    decision.grantId(),
                    decision.safeguardId(),
                    decision.evaluatedAt(),
                    payloadDigest,
                    prevHash,
                    recordHash,
                    decision.correlationId());
            chain.add(record);
            return record;
        }
    }

    @Override
    public List<DecisionAuditRecord> findByTenant(TenantId tenantId) {
        List<DecisionAuditRecord> chain = chainsByTenant.get(tenantId);
        if (chain == null) {
            return List.of();
        }
        synchronized (chain) {
            return List.copyOf(chain);
        }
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
