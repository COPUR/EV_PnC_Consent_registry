package com.evpnc.consent.registry.receipts;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Signs and verifies consent receipts with ECDSA P-256 (ES256) over canonical JSON (RC-REC-001).
 */
@Component
public class ReceiptSigningService {

    private static final String ALG = "ES256";
    private static final String TYP = "consent-receipt+jws";
    private static final String CANONICALIZATION = "RFC8785_JCS";
    private static final String DEFAULT_KEY_ID = "registry-es256-v1";
    private static final String DEFAULT_JWKS_URI = "http://localhost:18100/jwks.json";

    private final KeyPair keyPair;
    private final String keyId;
    private final String jwksUri;
    private final JsonMapper canonicalMapper;

    public ReceiptSigningService() {
        this(generateEcKeyPair(), DEFAULT_KEY_ID, DEFAULT_JWKS_URI);
    }

    @Autowired
    public ReceiptSigningService(@Value("${registry.auth.jwks-uri:}") String jwksUri) {
        this(generateEcKeyPair(), DEFAULT_KEY_ID, jwksUri);
    }

    public ReceiptSigningService(KeyPair keyPair, String keyId) {
        this(keyPair, keyId, DEFAULT_JWKS_URI);
    }

    public ReceiptSigningService(KeyPair keyPair, String keyId, String jwksUri) {
        this.keyPair = Objects.requireNonNull(keyPair, "keyPair must not be null");
        this.keyId = Objects.requireNonNull(keyId, "keyId must not be null");
        this.jwksUri = (jwksUri == null || jwksUri.isBlank()) ? DEFAULT_JWKS_URI : jwksUri.trim();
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
        String protectedHeader = base64Url(canonicalize(Map.of(
                "alg", ALG,
                "kid", keyId,
                "typ", TYP)));
        String signingInput = protectedHeader + "." + base64Url(canonicalPayload);
        String signature = signBytes(signingInput.getBytes(StandardCharsets.UTF_8));

        ConsentReceipt.JwsMetadata jws = new ConsentReceipt.JwsMetadata(
                ALG,
                keyId,
                TYP,
                CANONICALIZATION,
                payloadDigest,
                protectedHeader,
                signature,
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
        byte[] canonicalPayload = canonicalize(receipt.unsignedPayload());
        String expectedDigest = sha256Hex(canonicalPayload);
        if (!expectedDigest.equals(jws.payloadDigestSha256())) {
            return false;
        }
        String signingInput = jws.protectedHeader() + "." + base64Url(canonicalPayload);
        try {
            byte[] signatureBytes = Base64.getUrlDecoder().decode(jws.signature());
            Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
            verifier.initVerify(keyPair.getPublic());
            verifier.update(signingInput.getBytes(StandardCharsets.UTF_8));
            return verifier.verify(signatureBytes);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            return false;
        }
    }

    public PublicKey getPublicKey() {
        return keyPair.getPublic();
    }

    public String getKeyId() {
        return keyId;
    }

    private byte[] canonicalize(Object value) {
        return canonicalMapper.writeValueAsString(value).getBytes(StandardCharsets.UTF_8);
    }

    private String signBytes(byte[] signingInput) {
        try {
            Signature signer = Signature.getInstance("SHA256withECDSAinP1363Format");
            signer.initSign(keyPair.getPrivate());
            signer.update(signingInput);
            return base64Url(signer.sign());
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Unable to sign consent receipt", ex);
        }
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

    private static KeyPair generateEcKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            return generator.generateKeyPair();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Unable to initialize EC P-256 signing keypair", ex);
        }
    }
}
