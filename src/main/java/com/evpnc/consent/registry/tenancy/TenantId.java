package com.evpnc.consent.registry.tenancy;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import java.util.regex.Pattern;

/**
 * Validated tenant identifier (RC-TEN-001) used to isolate all consent state per eMSP tenant.
 */
public record TenantId(String value) {

    private static final Pattern VALID_TENANT_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$");

    public TenantId {
        if (value == null || value.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "TENANT_HEADER_MISSING",
                    "X-Tenant-Id header must not be blank");
        }
        String trimmed = value.trim();
        if (!VALID_TENANT_PATTERN.matcher(trimmed).matches()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "TENANT_ID_INVALID",
                    "X-Tenant-Id must be 1-64 alphanumeric, dot, underscore, or hyphen characters");
        }
        value = trimmed;
    }

    public static TenantId of(String rawTenantId) {
        return new TenantId(rawTenantId);
    }
}
