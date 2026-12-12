package com.evpnc.consent.registry.receipts;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Ephemeral in-memory ES256 signer with in-process key rotation for local/test usage only (blocked in production).
 */
public class LocalEphemeralReceiptSigner implements ReceiptSignerPort {

    public static final String MODE = "local-ephemeral";
    public static final String DEFAULT_KEY_ID = "registry-es256-v1";

    private final ConcurrentHashMap<String, KeyPair> keyPairs = new ConcurrentHashMap<>();
    private final List<String> keyOrder = new ArrayList<>();
    private final AtomicReference<String> activeKeyId;

    public LocalEphemeralReceiptSigner() {
        this(generateEcKeyPair(), DEFAULT_KEY_ID);
    }

    public LocalEphemeralReceiptSigner(String initialKeyId) {
        this(generateEcKeyPair(), requireKeyId(initialKeyId));
    }

    public LocalEphemeralReceiptSigner(KeyPair initialKeyPair, String initialKeyId) {
        Objects.requireNonNull(initialKeyPair, "initialKeyPair must not be null");
        String kid = requireKeyId(initialKeyId);
        this.keyPairs.put(kid, initialKeyPair);
        this.keyOrder.add(kid);
        this.activeKeyId = new AtomicReference<>(kid);
    }

    public String rotateKey(String newKeyId) {
        String kid = requireKeyId(newKeyId);
        synchronized (keyOrder) {
            if (!keyPairs.containsKey(kid)) {
                keyPairs.put(kid, generateEcKeyPair());
                keyOrder.add(kid);
            }
            activeKeyId.set(kid);
            return kid;
        }
    }

    @Override
    public SignedPayload sign(byte[] signingInput) {
        Objects.requireNonNull(signingInput, "signingInput must not be null");
        String kid = activeKeyId.get();
        KeyPair kp = keyPairs.get(kid);
        if (kp == null) {
            throw new IllegalStateException("Active keyPair missing for keyId=" + kid);
        }
        try {
            Signature signer = Signature.getInstance("SHA256withECDSAinP1363Format");
            signer.initSign(kp.getPrivate());
            signer.update(signingInput);
            String sig = Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
            return new SignedPayload(kid, sig);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Unable to sign consent receipt locally", ex);
        }
    }

    @Override
    public Optional<PublicKey> resolvePublicKey(String keyId) {
        if (keyId == null || keyId.isBlank()) {
            return Optional.empty();
        }
        KeyPair kp = keyPairs.get(keyId.trim());
        return kp == null ? Optional.empty() : Optional.of(kp.getPublic());
    }

    @Override
    public PublicKey activePublicKey() {
        KeyPair kp = keyPairs.get(activeKeyId.get());
        if (kp == null) {
            throw new IllegalStateException("Active keyPair missing");
        }
        return kp.getPublic();
    }

    @Override
    public String activeKeyId() {
        return activeKeyId.get();
    }

    @Override
    public Map<String, Object> exportJwks() {
        List<JWK> jwks = new ArrayList<>();
        synchronized (keyOrder) {
            for (String kid : keyOrder) {
                KeyPair kp = keyPairs.get(kid);
                if (kp != null && kp.getPublic() instanceof ECPublicKey ecPub) {
                    jwks.add(new ECKey.Builder(Curve.P_256, ecPub)
                            .keyID(kid)
                            .algorithm(JWSAlgorithm.ES256)
                            .keyUse(KeyUse.SIGNATURE)
                            .build()
                            .toPublicJWK());
                }
            }
        }
        return new JWKSet(jwks).toJSONObject();
    }

    @Override
    public String adapterMode() {
        return MODE;
    }

    private static String requireKeyId(String keyId) {
        if (keyId == null || keyId.isBlank()) {
            throw new IllegalArgumentException("keyId must not be blank");
        }
        return keyId.trim();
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
