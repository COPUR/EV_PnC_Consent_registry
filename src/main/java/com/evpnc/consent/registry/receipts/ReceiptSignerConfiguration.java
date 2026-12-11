package com.evpnc.consent.registry.receipts;

import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

/**
 * Twelve-Factor signer configuration selecting {@link KmsHsmReceiptSignerAdapter} or
 * {@link LocalEphemeralReceiptSigner}, failing closed when {@code ENV_PROFILE=production} uses ephemeral keys.
 */
@Configuration
public class ReceiptSignerConfiguration {

    @Bean
    ReceiptSignerPort receiptSignerPort(
            @Value("${registry.app.env-profile:local}") String envProfile,
            @Value("${registry.receipt.signer.mode:local-ephemeral}") String mode,
            @Value("${registry.receipt.signer.kms-base-url:}") String kmsBaseUrl,
            @Value("${registry.receipt.signer.kms-key-id:registry-es256-v1}") String kmsKeyId,
            @Value("${registry.receipt.signer.kms-auth-token:}") String kmsAuthToken,
            @Value("${registry.receipt.signer.kms-timeout-ms:3000}") long kmsTimeoutMs,
            ObjectMapper objectMapper,
            Clock clock) {
        String normalizedMode = mode == null ? "" : mode.trim().toLowerCase(java.util.Locale.ROOT);
        boolean prod = "production".equalsIgnoreCase(envProfile == null ? "" : envProfile.trim());
        if (LocalEphemeralReceiptSigner.MODE.equals(normalizedMode)) {
            if (prod) {
                throw new IllegalStateException(
                        "local-ephemeral receipt signer is forbidden when ENV_PROFILE=production");
            }
            return new LocalEphemeralReceiptSigner(kmsKeyId == null || kmsKeyId.isBlank()
                    ? LocalEphemeralReceiptSigner.DEFAULT_KEY_ID : kmsKeyId);
        }
        if (KmsHsmReceiptSignerAdapter.MODE.equals(normalizedMode)) {
            return new KmsHsmReceiptSignerAdapter(
                    kmsBaseUrl, kmsKeyId, kmsAuthToken, kmsTimeoutMs, objectMapper, clock);
        }
        throw new IllegalStateException("Unsupported CON_RECEIPT_SIGNER_MODE: " + mode);
    }
}
