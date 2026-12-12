package com.evpnc.consent.registry.mandate;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Immutable family-local EV agent mandate bounding scope, per-vehicle/day/month caps,
 * counterparty allow-list, and expiry (CON-40).
 */
public record AgentMandate(
        java.util.UUID mandateId, TenantId tenantId, String agentId, String driverRef, String vehicleId,
        MandateStatus status, Set<String> scopes, long perTxCapMinor, long dailyCapMinor, long monthlyCapMinor,
        String currency, Set<String> allowedCounterparties, Instant expiresAt, Instant revokedAt,
        String revocationReason, Instant createdAt, Instant updatedAt) {

    public AgentMandate {
        Objects.requireNonNull(mandateId, "mandateId must not be null");
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        agentId = requireText(agentId, "AGENT_ID_MISSING", "agentId must not be blank");
        driverRef = requireText(driverRef, "DRIVER_REF_MISSING", "driverRef must not be blank");
        vehicleId = requireText(vehicleId, "VEHICLE_ID_MISSING", "vehicleId must not be blank");
        Objects.requireNonNull(status, "status must not be null");
        if (scopes == null || scopes.isEmpty()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "MANDATE_SCOPES_MISSING", "scopes must not be empty");
        }
        if (perTxCapMinor < 0 || dailyCapMinor < perTxCapMinor) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "MANDATE_CAPS_INVALID",
                    "perTxCapMinor must be >= 0 and <= dailyCapMinor");
        }
        if (monthlyCapMinor < dailyCapMinor) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "MANDATE_CAPS_INVALID",
                    "dailyCapMinor must be <= monthlyCapMinor");
        }
        currency = requireText(currency, "CURRENCY_MISSING", "currency must not be blank").toUpperCase(Locale.ROOT);
        if (allowedCounterparties == null || allowedCounterparties.isEmpty()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "COUNTERPARTIES_MISSING",
                    "allowedCounterparties must not be empty");
        }
        Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        scopes = scopes.stream().filter(s -> s != null && !s.isBlank())
                .map(s -> s.trim().toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
        allowedCounterparties = allowedCounterparties.stream().filter(c -> c != null && !c.isBlank())
                .map(c -> c.trim().toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
    }

    public MandateStatus effectiveStatusAt(Instant at) {
        Objects.requireNonNull(at, "at must not be null");
        if (status == MandateStatus.REVOKED) {
            return MandateStatus.REVOKED;
        }
        return !at.isBefore(expiresAt) ? MandateStatus.EXPIRED : MandateStatus.ACTIVE;
    }

    public boolean permitsScope(String scope) {
        return scope != null && scopes.contains(scope.trim().toLowerCase(Locale.ROOT));
    }

    public boolean permitsCounterparty(String counterpartyId) {
        return counterpartyId != null && allowedCounterparties.contains(counterpartyId.trim().toLowerCase(Locale.ROOT));
    }

    public AgentMandate revoke(String reason, Instant at) {
        Objects.requireNonNull(at, "at must not be null");
        String cleanReason = (reason == null || reason.isBlank()) ? "Revoked by controller" : reason.trim();
        return new AgentMandate(mandateId, tenantId, agentId, driverRef, vehicleId, MandateStatus.REVOKED, scopes,
                perTxCapMinor, dailyCapMinor, monthlyCapMinor, currency, allowedCounterparties, expiresAt, at,
                cleanReason, createdAt, at);
    }

    private static String requireText(String val, String code, String msg) {
        if (val == null || val.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, code, msg);
        }
        return val.trim();
    }
}
