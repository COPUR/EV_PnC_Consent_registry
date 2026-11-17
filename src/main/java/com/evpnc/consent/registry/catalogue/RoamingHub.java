package com.evpnc.consent.registry.catalogue;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;

/**
 * Roaming hub recipient entry in the consent catalogue (RC-CAT-001).
 */
public record RoamingHub(
        TenantId tenantId,
        String hubId,
        String displayName,
        String jurisdictionCountry,
        boolean active,
        Instant updatedAt) {

    public RoamingHub {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (hubId == null || hubId.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "HUB_ID_MISSING", "hubId must not be blank");
        }
        if (displayName == null || displayName.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "HUB_NAME_MISSING",
                    "displayName must not be blank");
        }
        if (jurisdictionCountry == null || jurisdictionCountry.trim().length() != 2) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "HUB_JURISDICTION_INVALID",
                    "jurisdictionCountry must be a 2-letter ISO country code");
        }
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        hubId = hubId.trim().toLowerCase(Locale.ROOT);
        displayName = displayName.trim();
        jurisdictionCountry = jurisdictionCountry.trim().toUpperCase(Locale.ROOT);
    }

    public boolean isCrossBorderFromTurkey() {
        return !"TR".equals(jurisdictionCountry);
    }
}
