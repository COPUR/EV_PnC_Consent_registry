package com.evpnc.consent.registry.outbox;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Derives deterministic RFC 9562 UUIDv8 identifiers from canonical UTF-8 SHA-256 hashes (zero MD5).
 */
public final class DeterministicEventId {

    private DeterministicEventId() {
    }

    public static UUID forGrantChanged(String tenantId, UUID grantId, int version, String status) {
        Objects.requireNonNull(grantId, "grantId must not be null");
        if (version < 1) {
            throw new IllegalArgumentException("version must be >= 1");
        }
        return fromCanonical("ev.consent.grant-changed.v1|"
                + req(tenantId, "tenantId").toLowerCase(Locale.ROOT) + "|"
                + grantId.toString().toLowerCase(Locale.ROOT) + "|" + version + "|"
                + req(status, "status").toUpperCase(Locale.ROOT));
    }

    public static UUID forRevocationPropagation(String tenantId, UUID taskId, int attemptCount, String status) {
        Objects.requireNonNull(taskId, "taskId must not be null");
        if (attemptCount < 0) {
            throw new IllegalArgumentException("attemptCount must be >= 0");
        }
        return fromCanonical("ev.consent.revocation-propagation.v1|"
                + req(tenantId, "tenantId").toLowerCase(Locale.ROOT) + "|"
                + taskId.toString().toLowerCase(Locale.ROOT) + "|" + attemptCount + "|"
                + req(status, "status").toUpperCase(Locale.ROOT));
    }

    public static UUID fromCanonical(String canonicalInput) {
        String checked = req(canonicalInput, "canonicalInput");
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(checked.getBytes(StandardCharsets.UTF_8));
            hash[6] = (byte) ((hash[6] & 0x0F) | 0x80);
            hash[8] = (byte) ((hash[8] & 0x3F) | 0x80);
            return new UUID(ByteBuffer.wrap(hash, 0, 8).getLong(), ByteBuffer.wrap(hash, 8, 8).getLong());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    private static String req(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}
