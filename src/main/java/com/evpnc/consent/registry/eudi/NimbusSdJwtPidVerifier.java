package com.evpnc.consent.registry.eudi;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Cryptographic verifier for eIDAS 2.0 SD-JWT PID presentations and holder {@code kb+jwt}
 * key-binding proofs using ES256/RS256 allow-list only (CWE-347 safe; zero PII persisted).
 */
@Component
public class NimbusSdJwtPidVerifier {

    private static final String DEFAULT_AUDIENCE = "https://api.consent.evpnc.example/eudi/pid";
    private static final long CLOCK_SKEW_SECONDS = 30L;
    private static final Set<JWSAlgorithm> ALLOWED_ALGS = Set.of(JWSAlgorithm.ES256, JWSAlgorithm.RS256);

    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final String expectedAudience;

    @Autowired
    public NimbusSdJwtPidVerifier(ObjectMapper objectMapper, Clock clock,
            @Value("${con.eudi.expected-audience:" + DEFAULT_AUDIENCE + "}") String expectedAudience) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.expectedAudience = (expectedAudience == null || expectedAudience.isBlank())
                ? DEFAULT_AUDIENCE : expectedAudience.trim();
    }

    public VerifiedPidPresentation verify(String presentation, String expectedNonce,
            Function<String, Optional<TrustedPidIssuer>> issuerLookup) {
        if (presentation == null || presentation.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "EUDI_PRESENTATION_MISSING",
                    "sdJwtPresentation must not be blank");
        }
        if (expectedNonce == null || expectedNonce.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "EUDI_NONCE_MISSING", "nonce must not be blank");
        }
        String[] segments = presentation.trim().split("~", -1);
        if (segments.length < 2 || segments[0].isBlank() || segments[segments.length - 1].isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "EUDI_PRESENTATION_MALFORMED",
                    "SD-JWT presentation must contain issuer JWT and holder kb+jwt");
        }
        SignedJWT issuerJwt = parseAllowedJwt(segments[0], "EUDI_ISSUER_JWT_INVALID");
        JWTClaimsSet issuerClaims = readClaims(issuerJwt, "EUDI_ISSUER_JWT_INVALID");
        String issuerId = requireNonBlank(issuerClaims.getIssuer(), "EUDI_ISSUER_MISSING",
                "SD-JWT missing iss claim");
        TrustedPidIssuer trustedIssuer = Optional.ofNullable(issuerLookup.apply(issuerId))
                .flatMap(Function.identity())
                .filter(TrustedPidIssuer::active)
                .orElseThrow(() -> new DomainException(ErrorKind.FORBIDDEN, "EUDI_ISSUER_UNTRUSTED",
                        "Untrusted or inactive PID issuer: " + issuerId));

        verifyJwtSignature(issuerJwt, trustedIssuer.publicJwkJson(), "EUDI_PID_SIGNATURE_INVALID");
        Instant now = clock.instant();
        validateTemporalBounds(issuerClaims, now, "EUDI_PID_EXPIRED");
        verifySelectiveDisclosures(segments, issuerClaims);

        SignedJWT kbJwt = parseAllowedJwt(segments[segments.length - 1], "EUDI_KB_JWT_INVALID");
        JWTClaimsSet kbClaims = readClaims(kbJwt, "EUDI_KB_JWT_INVALID");
        JWK holderJwk = extractHolderJwk(issuerClaims);
        verifyJwtSignature(kbJwt, holderJwk, "EUDI_KB_JWT_SIGNATURE_INVALID");

        if (kbClaims.getAudience() == null || !kbClaims.getAudience().contains(expectedAudience)) {
            throw new DomainException(ErrorKind.FORBIDDEN, "EUDI_KB_JWT_AUDIENCE_INVALID",
                    "kb+jwt aud mismatch");
        }
        String actualNonce = readStringClaim(kbClaims, "nonce");
        if (!expectedNonce.trim().equals(actualNonce)) {
            throw new DomainException(ErrorKind.FORBIDDEN, "EUDI_KB_JWT_NONCE_INVALID",
                    "kb+jwt nonce mismatch");
        }
        int lastTilde = presentation.trim().lastIndexOf('~');
        String prefix = presentation.trim().substring(0, lastTilde + 1);
        String expectedSdHash = sha256Base64Url(prefix);
        if (!expectedSdHash.equals(readStringClaim(kbClaims, "sd_hash"))) {
            throw new DomainException(ErrorKind.FORBIDDEN, "EUDI_SD_HASH_INVALID",
                    "kb+jwt sd_hash mismatch");
        }
        try {
            return new VerifiedPidPresentation(trustedIssuer.issuerId(), trustedIssuer.assuranceLevel(),
                    EudiLegalBasis.EIDAS_2_ARF_PID_ONBOARDING, "sha256:" + sha256Hex(segments[0]),
                    holderJwk.computeThumbprint().toString());
        } catch (JOSEException ex) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "EUDI_HOLDER_KEY_INVALID",
                    "Failed computing holder JWK thumbprint");
        }
    }

    public static String computeJwkThumbprint(String publicJwkJson) {
        JWK jwk = parsePublicJwk(publicJwkJson);
        try {
            return jwk.computeThumbprint().toString();
        } catch (JOSEException ex) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "EUDI_JWK_INVALID", "Invalid JWK");
        }
    }

    private static JWK parsePublicJwk(String jwkJson) {
        if (jwkJson == null || jwkJson.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "EUDI_JWK_INVALID", "Public JWK required");
        }
        try {
            JWK jwk = JWK.parse(jwkJson);
            if (jwk.isPrivate() || (!(jwk instanceof ECKey) && !(jwk instanceof RSAKey))) {
                throw new DomainException(ErrorKind.BAD_REQUEST, "EUDI_JWK_INVALID",
                        "Expected EC or RSA public JWK");
            }
            return jwk;
        } catch (ParseException ex) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "EUDI_JWK_INVALID", "Malformed JWK JSON");
        }
    }

    private SignedJWT parseAllowedJwt(String compact, String errCode) {
        try {
            SignedJWT jwt = SignedJWT.parse(compact);
            JWSAlgorithm alg = jwt.getHeader().getAlgorithm();
            if (alg == null || !ALLOWED_ALGS.contains(alg)) {
                throw new DomainException(ErrorKind.BAD_REQUEST, "EUDI_UNSUPPORTED_ALGORITHM",
                        "Only ES256 and RS256 algorithms permitted");
            }
            return jwt;
        } catch (ParseException ex) {
            throw new DomainException(ErrorKind.BAD_REQUEST, errCode, "Malformed JWS presentation token");
        }
    }

    private JWTClaimsSet readClaims(SignedJWT jwt, String errCode) {
        try {
            return jwt.getJWTClaimsSet();
        } catch (ParseException ex) {
            throw new DomainException(ErrorKind.BAD_REQUEST, errCode, "Malformed JWT claims");
        }
    }

    private void verifyJwtSignature(SignedJWT jwt, String jwkJson, String errCode) {
        verifyJwtSignature(jwt, parsePublicJwk(jwkJson), errCode);
    }

    private void verifyJwtSignature(SignedJWT jwt, JWK jwk, String errCode) {
        try {
            JWSVerifier verifier;
            if (jwk instanceof ECKey ecKey && JWSAlgorithm.ES256.equals(jwt.getHeader().getAlgorithm())) {
                verifier = new ECDSAVerifier(ecKey.toECPublicKey());
            } else if (jwk instanceof RSAKey rsaKey && JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm())) {
                verifier = new RSASSAVerifier(rsaKey.toRSAPublicKey());
            } else {
                throw new DomainException(ErrorKind.BAD_REQUEST, "EUDI_UNSUPPORTED_ALGORITHM",
                        "JWK key type does not match ES256/RS256");
            }
            if (!jwt.verify(verifier)) {
                throw new DomainException(ErrorKind.FORBIDDEN, errCode, "Signature verification failed");
            }
        } catch (JOSEException ex) {
            throw new DomainException(ErrorKind.FORBIDDEN, errCode, "Signature verification failed");
        }
    }

    private void validateTemporalBounds(JWTClaimsSet claims, Instant now, String errCode) {
        Date exp = claims.getExpirationTime();
        if (exp == null || !exp.toInstant().plusSeconds(CLOCK_SKEW_SECONDS).isAfter(now)) {
            throw new DomainException(ErrorKind.FORBIDDEN, errCode, "PID credential expired");
        }
        Date nbf = claims.getNotBeforeTime();
        if (nbf != null && nbf.toInstant().minusSeconds(CLOCK_SKEW_SECONDS).isAfter(now)) {
            throw new DomainException(ErrorKind.FORBIDDEN, errCode, "PID credential not yet valid");
        }
    }

    private void verifySelectiveDisclosures(String[] segments, JWTClaimsSet claims) {
        String sdAlg = readStringClaim(claims, "_sd_alg");
        if (sdAlg != null && !"sha-256".equalsIgnoreCase(sdAlg)) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "EUDI_SD_ALG_UNSUPPORTED",
                    "Unsupported _sd_alg: " + sdAlg);
        }
        Object rawSd = claims.getClaim("_sd");
        List<?> digests = rawSd instanceof List<?> l ? l : List.of();
        for (int i = 1; i < segments.length - 1; i++) {
            String disclosure = segments[i];
            if (disclosure.isBlank()) {
                continue;
            }
            String digest = sha256Base64Url(disclosure);
            if (!digests.contains(digest)) {
                throw new DomainException(ErrorKind.FORBIDDEN, "EUDI_DISCLOSURE_TAMPERED",
                        "Selective disclosure digest not present in signed _sd array");
            }
            // Parse structure cleanly in memory and immediately discard PII values
            validateDisclosureShape(disclosure);
        }
    }

    private void validateDisclosureShape(String disclosureB64) {
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(disclosureB64);
            List<?> parts = objectMapper.readValue(decoded, List.class);
            if (parts == null || parts.size() < 2) {
                throw new DomainException(ErrorKind.BAD_REQUEST, "EUDI_DISCLOSURE_MALFORMED",
                        "Malformed SD-JWT disclosure");
            }
        } catch (IllegalArgumentException | JacksonException ex) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "EUDI_DISCLOSURE_MALFORMED",
                    "Malformed SD-JWT disclosure");
        }
    }

    private JWK extractHolderJwk(JWTClaimsSet claims) {
        Object cnfObj = claims.getClaim("cnf");
        if (!(cnfObj instanceof Map<?, ?> cnfMap) || !(cnfMap.get("jwk") instanceof Map<?, ?> jwkMap)) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "EUDI_HOLDER_KEY_MISSING",
                    "SD-JWT missing cnf.jwk confirmation key");
        }
        try {
            return parsePublicJwk(objectMapper.writeValueAsString(jwkMap));
        } catch (JacksonException ex) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "EUDI_HOLDER_KEY_MISSING",
                    "Invalid cnf.jwk object");
        }
    }

    private static String readStringClaim(JWTClaimsSet claims, String name) {
        Object val = claims.getClaim(name);
        return val instanceof String s ? s : null;
    }

    private static String requireNonBlank(String val, String code, String msg) {
        if (val == null || val.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, code, msg);
        }
        return val.trim();
    }

    private static String sha256Base64Url(String raw) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sha256Bytes(raw));
    }

    private static String sha256Hex(String raw) {
        return HexFormat.of().formatHex(sha256Bytes(raw));
    }

    private static byte[] sha256Bytes(String raw) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
