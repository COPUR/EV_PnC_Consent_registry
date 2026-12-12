package com.evpnc.consent.registry.eudi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.evpnc.consent.registry.grants.GrantRepository;
import com.evpnc.consent.registry.outbox.OutboxEvent;
import com.evpnc.consent.registry.outbox.OutboxRepository;
import com.evpnc.consent.registry.outbox.OutboxSupport;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:eudi_pid_it;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "CASE_INSENSITIVE_IDENTIFIERS=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class EudiPidBindingIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private OutboxRepository outboxRepository;
    @Autowired private GrantRepository grantRepository;
    @Autowired private JdbcEudiIdentityRepository eudiRepository;

    @Test
    void bindsEudiPidUnderNonConsentLegalBasisDiscardsPiiEnforcesIdorAndEmitsOutbox() throws Exception {
        String openapi = Files.readString(Path.of("openapi/ev-eudi-pid-v1.yaml"));
        String asyncapi = Files.readString(Path.of("asyncapi/ev-eudi-pid-events-v1.yaml"));
        assertThat(openapi).contains("openapi: 3.1.0", "/v1/identity/eudi/bindings:", "EIDAS_2_ARF_PID_ONBOARDING");
        assertThat(asyncapi).contains("asyncapi: 3.0.0", "ev.consent.eudi-pid-changed.v1");

        String tenant = "tr-eudi-" + UUID.randomUUID().toString().substring(0, 8);
        String driver = "drv_eudi_01";
        String emaid = "TR-EVP-C00038-1";
        UUID mandateId = UUID.randomUUID();
        String traceparent = "00-44444444444444444444444444444444-5555555555555555-01";

        ECKey issuerKey = new ECKeyGenerator(Curve.P_256).keyID("eudi-nvi-1").generate();
        ECKey holderKey = new ECKeyGenerator(Curve.P_256).keyID("holder-1").generate();
        String issuerBody = objectMapper.writeValueAsString(Map.of(
                "issuerId", "tr-nvi-eudi-pid",
                "displayName", "NVI EUDI PID Authority",
                "publicJwkJson", issuerKey.toPublicJWK().toJSONString(),
                "assuranceLevel", "HIGH",
                "active", true));

        // 1. Non-DPO/ADMIN DRIVER cannot register trusted PID issuers
        mockMvc.perform(post("/v1/identity/eudi/issuers")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", driver)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(issuerBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("EUDI_ISSUER_ROLE_FORBIDDEN"));

        mockMvc.perform(post("/v1/identity/eudi/issuers")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(issuerBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.issuerId").value("tr-nvi-eudi-pid"));
        // Update issuer & list issuers + reject invalid LoA
        mockMvc.perform(post("/v1/identity/eudi/issuers")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(issuerBody))
                .andExpect(status().isCreated());
        mockMvc.perform(get("/v1/identity/eudi/issuers").header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        mockMvc.perform(post("/v1/identity/eudi/issuers")
                        .header("X-Tenant-Id", tenant).header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "issuerId", "bad", "displayName", "Bad",
                                "publicJwkJson", issuerKey.toPublicJWK().toJSONString(),
                                "assuranceLevel", "LOW"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ASSURANCE_INVALID"));
        mockMvc.perform(post("/v1/identity/eudi/bindings")
                        .header("X-Tenant-Id", tenant).header("Idempotency-Key", "idem-pii-email")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "driver@example.com", "emaid", emaid,
                                "sdJwtPresentation", "p", "nonce", "n"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RAW_PII_FORBIDDEN"));

        // 2. Valid EUDI SD-JWT binds identity under EIDAS_2_ARF_PID_ONBOARDING with zero ConsentGrants
        String nonce = "nonce-it-1";
        String presentation = buildSdJwt(issuerKey, holderKey, "tr-nvi-eudi-pid",
                "https://api.consent.evpnc.example/eudi/pid", nonce, "SecretGivenName", "1990-05-01");
        String bindBody = objectMapper.writeValueAsString(Map.of(
                "driverRef", driver,
                "emaid", emaid,
                "sdJwtPresentation", presentation,
                "nonce", nonce,
                "mandateId", mandateId.toString()));
        MvcResult created = mockMvc.perform(post("/v1/identity/eudi/bindings")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-eudi-1")
                        .header("traceparent", traceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bindBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("BOUND"))
                .andExpect(jsonPath("$.legalBasis").value("EIDAS_2_ARF_PID_ONBOARDING"))
                .andExpect(jsonPath("$.traceparent").value(traceparent))
                .andReturn();
        String responseJson = created.getResponse().getContentAsString();
        assertThat(responseJson).doesNotContain("SecretGivenName", "1990-05-01");
        String bindingId = objectMapper.readTree(responseJson).get("bindingId").asString();

        // Not GDPR consent: zero ConsentGrant rows created
        assertThat(grantRepository.findByTenant(TenantId.of(tenant))).isEmpty();

        // Replay + conflict + cross-driver IDOR checks
        mockMvc.perform(post("/v1/identity/eudi/bindings")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-eudi-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bindBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bindingId").value(bindingId));
        mockMvc.perform(post("/v1/identity/eudi/bindings")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-eudi-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", driver, "emaid", "TR-EVP-DIFF-9",
                                "sdJwtPresentation", presentation, "nonce", nonce,
                                "mandateId", mandateId.toString()))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_CONFLICT"));
        mockMvc.perform(post("/v1/identity/eudi/bindings")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-eudi-1")
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_other")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bindBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));

        // 3. Invalid/spoofed audience persists REJECTED binding + replays cached rejection idempotently
        String badPres = buildSdJwt(issuerKey, holderKey, "tr-nvi-eudi-pid",
                "https://spoofed.example", "nonce-bad", "SensitiveName", "1985-01-01");
        String badBody = objectMapper.writeValueAsString(Map.of(
                "driverRef", driver, "emaid", "TR-EVP-C00038-2",
                "sdJwtPresentation", badPres, "nonce", "nonce-bad",
                "mandateId", mandateId.toString()));
        mockMvc.perform(post("/v1/identity/eudi/bindings")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-eudi-bad")
                        .header("traceparent", traceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("EUDI_KB_JWT_AUDIENCE_INVALID"));
        mockMvc.perform(post("/v1/identity/eudi/bindings")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-eudi-bad")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("EUDI_KB_JWT_AUDIENCE_INVALID"));

        // Replay of 400 BAD_REQUEST rejection preserves HTTP 400 status
        String bad400Body = objectMapper.writeValueAsString(Map.of(
                "driverRef", driver, "emaid", "TR-EVP-C00038-3",
                "sdJwtPresentation", "malformed-sd-jwt", "nonce", "n400"));
        mockMvc.perform(post("/v1/identity/eudi/bindings")
                        .header("X-Tenant-Id", tenant).header("Idempotency-Key", "idem-eudi-bad400")
                        .contentType(MediaType.APPLICATION_JSON).content(bad400Body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EUDI_PRESENTATION_MALFORMED"));
        mockMvc.perform(post("/v1/identity/eudi/bindings")
                        .header("X-Tenant-Id", tenant).header("Idempotency-Key", "idem-eudi-bad400")
                        .contentType(MediaType.APPLICATION_JSON).content(bad400Body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EUDI_PRESENTATION_MALFORMED"));

        // 4. Get, list, IDOR GET, and idempotent revoke binding
        mockMvc.perform(get("/v1/identity/eudi/bindings/" + bindingId)
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", driver))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bindingId").value(bindingId));
        mockMvc.perform(get("/v1/identity/eudi/bindings/" + bindingId)
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_other"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));
        mockMvc.perform(get("/v1/identity/eudi/bindings")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", driver))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));
        mockMvc.perform(post("/v1/identity/eudi/bindings/" + bindingId + "/revoke")
                        .header("X-Tenant-Id", tenant)
                        .header("traceparent", traceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"wallet_lost\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));
        mockMvc.perform(post("/v1/identity/eudi/bindings/" + bindingId + "/revoke")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));

        // 5. Verify CloudEvents outbox events contain no PII and enforce pseudonymous fields
        List<OutboxEvent> events = outboxRepository.findEvents(tenant,
                List.of(OutboxSupport.PRODUCER_CONSENT_REGISTRY),
                "ev.consent.eudi-pid-changed.v1", List.of(), null, driver, 20);
        assertThat(events.stream().map(OutboxEvent::eventType).toList())
                .contains("EudiPidBound", "EudiPidRejected", "EudiPidRevoked");
        String allPayloads = events.stream().map(OutboxEvent::payloadJson).reduce("", String::concat);
        assertThat(allPayloads).doesNotContain("SecretGivenName", "SensitiveName", "1990-05-01");
        JsonNode headers = objectMapper.readTree(events.getFirst().headersJson());
        assertThat(headers.get("traceparent").asString()).isEqualTo(traceparent);
        assertThat(headers.get("mandateid").asString()).startsWith("mnd-");
        assertThat(eudiRepository.findBindings(TenantId.of(tenant), driver)).hasSize(3);
    }

    private String buildSdJwt(ECKey issuerKey, ECKey holderKey, String issuerId, String aud, String nonce,
            String givenName, String birthdate) throws Exception {
        Instant now = Instant.now();
        String d1 = b64(objectMapper.writeValueAsString(List.of("s1", "given_name", givenName)));
        String d2 = b64(objectMapper.writeValueAsString(List.of("s2", "birthdate", birthdate)));
        JWTClaimsSet issuerClaims = new JWTClaimsSet.Builder()
                .issuer(issuerId)
                .issueTime(Date.from(now.minusSeconds(10)))
                .expirationTime(Date.from(now.plusSeconds(600)))
                .claim("vct", "urn:eu:europa:ec:eudi:pid:1")
                .claim("_sd_alg", "sha-256")
                .claim("_sd", List.of(sha256B64(d1), sha256B64(d2)))
                .claim("cnf", Map.of("jwk", holderKey.toPublicJWK().toJSONObject()))
                .build();
        SignedJWT issuerJwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256).type(new JOSEObjectType("vc+sd-jwt")).build(),
                issuerClaims);
        issuerJwt.sign(new ECDSASigner(issuerKey));
        String prefix = issuerJwt.serialize() + "~" + d1 + "~" + d2 + "~";
        SignedJWT kbJwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256).type(new JOSEObjectType("kb+jwt")).build(),
                new JWTClaimsSet.Builder()
                        .audience(aud).issueTime(Date.from(now))
                        .claim("nonce", nonce).claim("sd_hash", sha256B64(prefix)).build());
        kbJwt.sign(new ECDSASigner(holderKey));
        return prefix + kbJwt.serialize();
    }

    private static String b64(String raw) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256B64(String raw) throws Exception {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
    }
}
