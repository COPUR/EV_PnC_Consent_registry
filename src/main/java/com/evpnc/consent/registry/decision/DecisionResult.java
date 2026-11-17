package com.evpnc.consent.registry.decision;

import java.time.Instant;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Policy Decision Point evaluation output governing hub token sync and roaming transfer.
 */
public record DecisionResult(
        UUID decisionId,
        String tenantId,
        String driverRef,
        String hubId,
        String purposeCode,
        Set<String> requestedDataCategories,
        DecisionOutcome outcome,
        DecisionReasonCode reasonCode,
        String reasonDetail,
        int ttlSeconds,
        boolean failClosed,
        Instant evaluatedAt,
        Instant expiresAt,
        UUID grantId,
        UUID safeguardId,
        String policyVersion,
        String correlationId) {

    public DecisionResult {
        requestedDataCategories = requestedDataCategories == null
                ? Set.of()
                : Collections.unmodifiableSortedSet(new TreeSet<>(requestedDataCategories));
    }
}
