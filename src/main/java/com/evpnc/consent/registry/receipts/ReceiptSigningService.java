package com.evpnc.consent.registry.receipts;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Signs and verifies consent receipts with ECDSA P-256 (ES256) over canonical JSON via {@link ReceiptSignerPort}.
 */
@Component
public class ReceiptSigningService {

    private static final String ALG = "ES256";
    private static final String TYP = "consent-receipt+jws";
    private static final String CANONICALIZATION = "RFC8785_JCS";

    private final ReceiptSignerPort signer;
    private final String jwksUri;
    private final JsonMapper canonicalMapper;

    public ReceiptSigningService() {
        this(new LocalEphemeralReceiptSigner(), "");
    }

    public ReceiptSigningService(KeyPair keyPair, String keyId) {
        this(keyPair, keyId, "");
    }

    public ReceiptSigningService(KeyPair keyPair, String keyId, String jwksUri) {
        this(new LocalEphemeralReceiptSigner(keyPair, keyId), jwksUri);
    }

    @Autowired
    public ReceiptSigningService(
            ReceiptSignerPort signer,
            @Value("${registry.receipt.signer.jwks-uri:}") String jwksUri) {
        this.signer = Objects.requireNonNull(signer, "signer must not be null");
        this.jwksUri = jwksUri == null ? "" : jwksUri.trim();
        this.canonicalMapper = JsonMapper.builder()
                .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
                .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .build();
    }

    public ConsentReceipt sign(ConsentReceipt.UnsignedReceipt unsigned, Instant signedAt) {
        Objects.requireNonNull(unsigned, "unsigned must not be null");
        Objects.requireNonNull(signedAt, "signedAt must not be null");

        byte[] canonicalPayload = canonicalize(unsigned);
        String payloadDigest = sha256Hex(canonicalPayload);
        String activeKeyId = signer.activeKeyId();
        String protectedHeader = base64Url(canonicalize(Map.of(
                "alg", ALG,
                "kid", activeKeyId,
                "typ", TYP)));
        String signingInput = protectedHeader + "." + base64Url(canonicalPayload);
        ReceiptSignerPort.SignedPayload signed = signer.sign(signingInput.getBytes(StandardCharsets.UTF_8));
        String usedKid = (signed.keyId() != null && !signed.keyId().isBlank()) ? signed.keyId() : activeKeyId;
        if (!usedKid.equals(activeKeyId)) {
            protectedHeader = base64Url(canonicalize(Map.of(
                    "alg", ALG,
                    "kid", usedKid,
                    "typ", TYP)));
            signingInput = protectedHeader + "." + base64Url(canonicalPayload);
            signed = signer.sign(signingInput.getBytes(StandardCharsets.UTF_8));
            usedKid = (signed.keyId() != null && !signed.keyId().isBlank()) ? signed.keyId() : usedKid;
        }

        ConsentReceipt.JwsMetadata jws = new ConsentReceipt.JwsMetadata(
                ALG,
                usedKid,
                TYP,
                CANONICALIZATION,
                payloadDigest,
                protectedHeader,
                signed.signatureBase64Url(),
                jwksUri,
                signedAt);

        return new ConsentReceipt(
                unsigned.schemaVersion(),
                unsigned.receiptId(),
                unsigned.grantId(),
                unsigned.tenantId(),
                unsigned.version(),
                unsigned.status(),
                unsigned.language(),
                unsigned.jurisdiction(),
                unsigned.collectionMethod(),
                unsigned.consentTimestamp(),
                unsigned.issuedAt(),
                unsigned.expiresAt(),
                unsigned.revokedAt(),
                unsigned.piiPrincipal(),
                unsigned.piiControllers(),
                unsigned.services(),
                unsigned.safeguard(),
                unsigned.sensitivePiiCategoriesIncluded(),
                unsigned.privacyNoticeUri(),
                jws);
    }

    public boolean verify(ConsentReceipt receipt) {
        if (receipt == null || receipt.jws() == null) {
            return false;
        }
        ConsentReceipt.JwsMetadata jws = receipt.jws();
        if (!ALG.equals(jws.alg()) || jws.kid() == null || jws.kid().isBlank()
                || jws.signature() == null || jws.signature().isBlank()
                || jws.protectedHeader() == null || jws.protectedHeader().isBlank()) {
            return false;
        }
        Optional<PublicKey> publicKey = signer.resolvePublicKey(jws.kid());
        if (publicKey.isEmpty()) {
            return false;
        }
        byte[] canonicalPayload = canonicalize(receipt.unsignedPayload());
        String expectedDigest = sha256Hex(canonicalPayload);
        if (!expectedDigest.equals(jws.payloadDigestSha256())) {
            return false;
        }
        try {
            byte[] headerBytes = Base64.getUrlDecoder().decode(jws.protectedHeader());
            Map<?, ?> header = canonicalMapper.readValue(headerBytes, Map.class);
            if (header == null || !ALG.equals(header.get("alg")) || !TYP.equals(header.get("typ"))
                    || !jws.kid().equals(header.get("kid"))) {
                return false;
            }
            String signingInput = jws.protectedHeader() + "." + base64Url(canonicalPayload);
            byte[] signatureBytes = Base64.getUrlDecoder().decode(jws.signature());
            Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
            verifier.initVerify(publicKey.get());
            verifier.update(signingInput.getBytes(StandardCharsets.UTF_8));
            return verifier.verify(signatureBytes);
        } catch (GeneralSecurityException | IllegalArgumentException | tools.jackson.core.JacksonException ex) {
            return false;
        }
    }

    public PublicKey getPublicKey() {
        return signer.activePublicKey();
    }

    public String getKeyId() {
        return signer.activeKeyId();
    }

    public Map<String, Object> exportJwks() {
        return signer.exportJwks();
    }

    private byte[] canonicalize(Object value) {
        return canonicalMapper.writeValueAsString(value).getBytes(StandardCharsets.UTF_8);
    }

    private static String sha256Hex(byte[] input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    private static String base64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
