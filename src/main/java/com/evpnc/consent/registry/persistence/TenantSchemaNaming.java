package com.evpnc.consent.registry.persistence;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Deterministic, collision-resistant PostgreSQL schema naming for tenant isolation (RC-TEN-001).
 */
public final class TenantSchemaNaming {

    public static final String GLOBAL_SCHEMA = "registry_global";

    private static final String TENANT_PREFIX = "tenant_";
    private static final int MAX_PREFIX_LENGTH = 32;
    private static final int HASH_HEX_LENGTH = 12;
    private static final Pattern VALID_TENANT_SCHEMA = Pattern.compile("^tenant_[a-z0-9_]{1,56}$");

    private TenantSchemaNaming() {
    }

    public static String schemaForTenant(TenantId tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        String raw = tenantId.value();
        String sanitized = raw.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        if (sanitized.isEmpty()) {
            sanitized = "t";
        }
        if (sanitized.length() > MAX_PREFIX_LENGTH) {
            sanitized = sanitized.substring(0, MAX_PREFIX_LENGTH);
        }
        String suffix = sha256Hex(raw).substring(0, HASH_HEX_LENGTH);
        String schemaName = TENANT_PREFIX + sanitized + "_" + suffix;
        validateSchemaName(schemaName);
        return schemaName;
    }

    public static void validateSchemaName(String schemaName) {
        if (schemaName == null) {
            throw new IllegalArgumentException("Schema name must not be null");
        }
        if (GLOBAL_SCHEMA.equals(schemaName)) {
            return;
        }
        if (!VALID_TENANT_SCHEMA.matcher(schemaName).matches()) {
            throw new IllegalArgumentException("Invalid tenant schema identifier: " + schemaName);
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
