package com.evpnc.consent.registry.eudi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.evpnc.consent.registry.shared.DomainException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class EudiSdJwtPidVerifierTest {

    private static final String AUDIENCE = "https://api.consent.evpnc.example/eudi/pid";
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Instant now = Instant.parse("2026-12-12T13:00:00Z");
    private final Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);
    private final NimbusSdJwtPidVerifier verifier = new NimbusSdJwtPidVerifier(objectMapper, fixedClock, AUDIENCE);

    @Test
    void verifiesValidEs256SdJwtAndHolderKbJwtAndRejectsForgedOrMismatchedPresentations() throws Exception {
        ECKey issuerKey = new ECKeyGenerator(Curve.P_256).keyID("pid-issuer-1").generate();
        ECKey holderKey = new ECKeyGenerator(Curve.P_256).keyID("wallet-holder-1").generate();
        String trustedJwkJson = issuerKey.toPublicJWK().toJSONString();
        String issuerThumbprint = issuerKey.toPublicJWK().computeThumbprint().toString();
        String nonce = "nonce-eudi-001";
        String presentation = buildSdJwtPresentation(
                issuerKey, holderKey, "tr-nvi-eudi-pid", AUDIENCE, nonce, now.plusSeconds(600));

        VerifiedPidPresentation verified = verifier.verify(
                presentation, nonce,
                iss -> iss.equals("tr-nvi-eudi-pid")
                        ? java.util.Optional.of(new TrustedPidIssuer(
                                com.evpnc.consent.registry.tenancy.TenantId.of("tr-01"),
                                iss, "NVI PID Authority", trustedJwkJson, issuerThumbprint, "HIGH", true, now))
                        : java.util.Optional.empty());

        assertThat(verified.issuerId()).isEqualTo("tr-nvi-eudi-pid");
        assertThat(verified.assuranceLevel()).isEqualTo("HIGH");
        assertThat(verified.legalBasis()).isEqualTo(EudiLegalBasis.EIDAS_2_ARF_PID_ONBOARDING);
        assertThat(verified.credentialHash()).startsWith("sha256:");
        assertThat(verified.holderJwkThumbprint()).isEqualTo(holderKey.toPublicJWK().computeThumbprint().toString());

        // Reject alg=none bypass (CWE-347)
        String unsignedHeader = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\",\"typ\":\"vc+sd-jwt\"}".getBytes(StandardCharsets.UTF_8));
        String body = presentation.split("\\.", -1)[1];
        String suffix = presentation.substring(presentation.indexOf('~'));
        assertThatThrownBy(() -> verifier.verify(unsignedHeader + "." + body + "." + suffix, nonce, i -> null))
                .isInstanceOf(DomainException.class);

        // Reject HS256 key confusion attack
        String hsToken = createHs256Jwt(trustedJwkJson.getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> verifier.verify(hsToken + suffix, nonce,
                i -> java.util.Optional.of(new TrustedPidIssuer(
                        com.evpnc.consent.registry.tenancy.TenantId.of("tr-01"),
                        "tr-nvi-eudi-pid", "NVI", trustedJwkJson, issuerThumbprint, "HIGH", true, now))))
                .isInstanceOf(DomainException.class);

        // Reject wrong KB-JWT audience (server-enforced audience cannot be spoofed)
        String wrongAudPres = buildSdJwtPresentation(
                issuerKey, holderKey, "tr-nvi-eudi-pid", "https://attacker.example", nonce, now.plusSeconds(600));
        assertThatThrownBy(() -> verifier.verify(wrongAudPres, nonce,
                i -> java.util.Optional.of(new TrustedPidIssuer(
                        com.evpnc.consent.registry.tenancy.TenantId.of("tr-01"),
                        i, "NVI", trustedJwkJson, issuerThumbprint, "HIGH", true, now))))
                .isInstanceOf(DomainException.class);

        // Reject tampered selective disclosure digest
        String tamperedDisclosure = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("[\"salt1\",\"given_name\",\"Tampered\"]".getBytes(StandardCharsets.UTF_8));
        String[] parts = presentation.split("~", -1);
        String tamperedPres = parts[0] + "~" + tamperedDisclosure + "~" + parts[2];
        assertThatThrownBy(() -> verifier.verify(tamperedPres, nonce,
                i -> java.util.Optional.of(new TrustedPidIssuer(
                        com.evpnc.consent.registry.tenancy.TenantId.of("tr-01"),
                        i, "NVI", trustedJwkJson, issuerThumbprint, "HIGH", true, now))))
                .isInstanceOf(DomainException.class);

        // Reject expired, untrusted issuer, wrong nonce, malformed presentation, invalid JWK
        java.util.function.Function<String, java.util.Optional<TrustedPidIssuer>> validLookup =
                i -> "tr-nvi-eudi-pid".equals(i)
                        ? java.util.Optional.of(new TrustedPidIssuer(
                                com.evpnc.consent.registry.tenancy.TenantId.of("tr-01"),
                                i, "NVI", trustedJwkJson, issuerThumbprint, "HIGH", true, now))
                        : java.util.Optional.empty();
        String expiredPres = buildSdJwtPresentation(
                issuerKey, holderKey, "tr-nvi-eudi-pid", AUDIENCE, nonce, now.minusSeconds(120));
        assertThatThrownBy(() -> verifier.verify(expiredPres, nonce, validLookup))
                .isInstanceOf(DomainException.class).extracting("errorCode").isEqualTo("EUDI_PID_EXPIRED");
        assertThatThrownBy(() -> verifier.verify(presentation, "wrong-nonce", validLookup))
                .isInstanceOf(DomainException.class)
                .extracting("errorCode").isEqualTo("EUDI_KB_JWT_NONCE_INVALID");
        String unknownIssPres = buildSdJwtPresentation(
                issuerKey, holderKey, "unknown-issuer", AUDIENCE, nonce, now.plusSeconds(600));
        assertThatThrownBy(() -> verifier.verify(unknownIssPres, nonce, validLookup))
                .isInstanceOf(DomainException.class).extracting("errorCode").isEqualTo("EUDI_ISSUER_UNTRUSTED");
        assertThatThrownBy(() -> verifier.verify("not-an-sd-jwt", nonce, validLookup))
                .isInstanceOf(DomainException.class)
                .extracting("errorCode").isEqualTo("EUDI_PRESENTATION_MALFORMED");
        assertThatThrownBy(() -> verifier.verify("", nonce, validLookup))
                .isInstanceOf(DomainException.class).extracting("errorCode").isEqualTo("EUDI_PRESENTATION_MISSING");
        assertThatThrownBy(() -> verifier.verify(presentation, "", validLookup))
                .isInstanceOf(DomainException.class).extracting("errorCode").isEqualTo("EUDI_NONCE_MISSING");
        assertThatThrownBy(() -> NimbusSdJwtPidVerifier.computeJwkThumbprint(issuerKey.toJSONString()))
                .isInstanceOf(DomainException.class).extracting("errorCode").isEqualTo("EUDI_JWK_INVALID");
        assertThatThrownBy(() -> NimbusSdJwtPidVerifier.computeJwkThumbprint("bad-json"))
                .isInstanceOf(DomainException.class).extracting("errorCode").isEqualTo("EUDI_JWK_INVALID");

        // RS256 valid verification + wrong-key signature mismatch + future nbf + tampered kb sd_hash
        RSAKey rsaIssuer = new RSAKeyGenerator(2048).keyID("rsa-issuer-1").generate();
        String rsaPubJson = rsaIssuer.toPublicJWK().toJSONString();
        String rsaThumb = rsaIssuer.toPublicJWK().computeThumbprint().toString();
        String rsaPres = buildRsaSdJwtPresentation(rsaIssuer, holderKey, "eu-rsa-pid", AUDIENCE, nonce);
        VerifiedPidPresentation rsaVerified = verifier.verify(rsaPres, nonce,
                i -> "eu-rsa-pid".equals(i)
                        ? java.util.Optional.of(new TrustedPidIssuer(
                                com.evpnc.consent.registry.tenancy.TenantId.of("tr-01"),
                                i, "EU RSA PID", rsaPubJson, rsaThumb, "SUBSTANTIAL", true, now))
                        : java.util.Optional.empty());
        assertThat(rsaVerified.assuranceLevel()).isEqualTo("SUBSTANTIAL");

        ECKey rogueKey = new ECKeyGenerator(Curve.P_256).keyID("rogue").generate();
        String roguePres = buildSdJwtPresentation(
                rogueKey, holderKey, "tr-nvi-eudi-pid", AUDIENCE, nonce, now.plusSeconds(600));
        assertThatThrownBy(() -> verifier.verify(roguePres, nonce, validLookup))
                .isInstanceOf(DomainException.class).extracting("errorCode").isEqualTo("EUDI_PID_SIGNATURE_INVALID");

        String futurePres = buildSdJwtPresentation(
                issuerKey, holderKey, "tr-nvi-eudi-pid", AUDIENCE, nonce, now.plusSeconds(600),
                now.plusSeconds(300));
        assertThatThrownBy(() -> verifier.verify(futurePres, nonce, validLookup))
                .isInstanceOf(DomainException.class).extracting("errorCode").isEqualTo("EUDI_PID_EXPIRED");

        String badSdHashPres = parts[0] + "~" + parts[1] + "~"
                + buildKbJwt(holderKey, AUDIENCE, nonce, "tampered-sd-hash");
        assertThatThrownBy(() -> verifier.verify(badSdHashPres, nonce, validLookup))
                .isInstanceOf(DomainException.class).extracting("errorCode").isEqualTo("EUDI_SD_HASH_INVALID");
    }

    private String buildSdJwtPresentation(ECKey issuerKey, ECKey holderKey, String issuerId,
            String aud, String nonce, Instant exp) throws Exception {
        return buildSdJwtPresentation(issuerKey, holderKey, issuerId, aud, nonce, exp, now.minusSeconds(30));
    }

    private String buildSdJwtPresentation(ECKey issuerKey, ECKey holderKey, String issuerId,
            String aud, String nonce, Instant exp, Instant nbf) throws Exception {
        String disclosureJson = objectMapper.writeValueAsString(List.of("salt1", "given_name", "Ada"));
        String disclosureB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(disclosureJson.getBytes(StandardCharsets.UTF_8));
        String digestB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(disclosureB64.getBytes(StandardCharsets.UTF_8)));

        JWTClaimsSet issuerClaims = new JWTClaimsSet.Builder()
                .issuer(issuerId)
                .issueTime(Date.from(now.minusSeconds(30)))
                .notBeforeTime(Date.from(nbf))
                .expirationTime(Date.from(exp))
                .claim("vct", "urn:eu:europa:ec:eudi:pid:1")
                .claim("_sd_alg", "sha-256")
                .claim("_sd", List.of(digestB64))
                .claim("cnf", Map.of("jwk", holderKey.toPublicJWK().toJSONObject()))
                .build();
        SignedJWT issuerJwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256).type(new JOSEObjectType("vc+sd-jwt")).build(),
                issuerClaims);
        issuerJwt.sign(new ECDSASigner(issuerKey));

        String sdJwtWithoutKb = issuerJwt.serialize() + "~" + disclosureB64 + "~";
        String sdHash = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(sdJwtWithoutKb.getBytes(StandardCharsets.UTF_8)));
        return sdJwtWithoutKb + buildKbJwt(holderKey, aud, nonce, sdHash);
    }

    private String buildRsaSdJwtPresentation(RSAKey issuerKey, ECKey holderKey, String issuerId,
            String aud, String nonce) throws Exception {
        JWTClaimsSet issuerClaims = new JWTClaimsSet.Builder()
                .issuer(issuerId).issueTime(Date.from(now.minusSeconds(10)))
                .expirationTime(Date.from(now.plusSeconds(600)))
                .claim("cnf", Map.of("jwk", holderKey.toPublicJWK().toJSONObject())).build();
        SignedJWT issuerJwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).type(new JOSEObjectType("vc+sd-jwt")).build(),
                issuerClaims);
        issuerJwt.sign(new RSASSASigner(issuerKey));
        String sdJwtWithoutKb = issuerJwt.serialize() + "~";
        String sdHash = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(sdJwtWithoutKb.getBytes(StandardCharsets.UTF_8)));
        return sdJwtWithoutKb + buildKbJwt(holderKey, aud, nonce, sdHash);
    }

    private String buildKbJwt(ECKey holderKey, String aud, String nonce, String sdHash) throws Exception {
        JWTClaimsSet kbClaims = new JWTClaimsSet.Builder()
                .audience(aud).issueTime(Date.from(now))
                .claim("nonce", nonce).claim("sd_hash", sdHash).build();
        SignedJWT kbJwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256).type(new JOSEObjectType("kb+jwt")).build(),
                kbClaims);
        kbJwt.sign(new ECDSASigner(holderKey));
        return kbJwt.serialize();
    }

    private String createHs256Jwt(byte[] secret) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer("tr-nvi-eudi-pid")
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(600)))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(secret));
        return jwt.serialize();
    }
}
