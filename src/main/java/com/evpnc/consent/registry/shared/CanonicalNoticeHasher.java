package com.evpnc.consent.registry.shared;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Computes canonical SHA-256 digests over normalized consent notice attributes.
 */
public final class CanonicalNoticeHasher {

    private static final String PREFIX = "sha256:";

    private CanonicalNoticeHasher() {
    }

    public static String computeHash(
            String purposeCode,
            String noticeVersion,
            String language,
            String title,
            String content) {
        String normalizedPurpose = normalizeRequired(purposeCode, "purposeCode")
                .toUpperCase(Locale.ROOT);
        String normalizedVersion = normalizeRequired(noticeVersion, "noticeVersion");
        String normalizedLanguage = (language == null || language.isBlank())
                ? "tr"
                : language.trim().toLowerCase(Locale.ROOT);
        String normalizedTitle = normalizeRequired(title, "title");
        String normalizedContent = normalizeRequired(content, "content")
                .replace("\r\n", "\n")
                .replace('\r', '\n');

        String canonical = encodeField("purposeCode", normalizedPurpose)
                + encodeField("noticeVersion", normalizedVersion)
                + encodeField("language", normalizedLanguage)
                + encodeField("title", normalizedTitle)
                + encodeField("content", normalizedContent);

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return PREFIX + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    private static String normalizeRequired(String raw, String fieldName) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return raw.trim();
    }

    private static String encodeField(String name, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        return name + "=" + bytes.length + ":" + value + "\n";
    }
}
