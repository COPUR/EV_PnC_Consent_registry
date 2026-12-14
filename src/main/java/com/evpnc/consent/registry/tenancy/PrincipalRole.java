package com.evpnc.consent.registry.tenancy;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import java.util.Locale;

/**
 * Caller role inside a tenant scope used to enforce ownership and separation of duties (RC-TEN-002).
 */
public enum PrincipalRole {
    DRIVER,
    EMSP_SERVICE,
    EDEVLET_BRIDGE,
    DPO,
    ADMIN;

    public static PrincipalRole parseOrDefault(String rawRole, PrincipalRole defaultRole) {
        if (rawRole == null || rawRole.isBlank()) {
            return defaultRole;
        }
        String normalized = rawRole.trim().toUpperCase(Locale.ROOT);
        if ("SERVICE".equals(normalized)) {
            return EMSP_SERVICE;
        }
        try {
            return PrincipalRole.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "PRINCIPAL_ROLE_INVALID",
                    "Unsupported X-Principal-Role: " + rawRole.trim());
        }
    }
}
