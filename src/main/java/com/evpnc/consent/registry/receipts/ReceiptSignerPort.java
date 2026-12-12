package com.evpnc.consent.registry.receipts;

import java.security.PublicKey;
import java.util.Map;
import java.util.Optional;

/**
 * Port for signing ES256 consent receipt JWS payloads and resolving public verification keys (CON-32 / RC-REC-001).
 */
public interface ReceiptSignerPort {

    record SignedPayload(String keyId, String signatureBase64Url) {
    }

    SignedPayload sign(byte[] signingInput);

    Optional<PublicKey> resolvePublicKey(String keyId);

    PublicKey activePublicKey();

    String activeKeyId();

    Map<String, Object> exportJwks();

    String adapterMode();
}
