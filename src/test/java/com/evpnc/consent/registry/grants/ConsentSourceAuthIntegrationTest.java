package com.evpnc.consent.registry.grants;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardStatus;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class ConsentSourceAuthIntegrationTest {

    private static final String ISSUER = "https://auth.evpnc.local";
    private static final String AUDIENCE = "evpnc-consent-decision";
    private static HttpServer jwksServer;
    private static RSAKey signingKey;

    @DynamicPropertySource
    static void registerAuthProperties(DynamicPropertyRegistry registry) throws Exception {
        signingKey = new RSAKeyGenerator(2048).keyID("k-src-1").generate();
        byte[] payload = new JWKSet(signingKey.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        jwksServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwksServer.createContext("/jwks.json", ex -> {
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, payload.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(payload);
            }
        });
        jwksServer.start();
        registry.add("registry.auth.enabled", () -> "true");
        registry.add("registry.auth.jwks-uri",
                () -> "http://127.0.0.1:" + jwksServer.getAddress().getPort() + "/jwks.json");
        registry.add("registry.auth.issuer-uri", () -> ISSUER);
        registry.add("registry.auth.audience", () -> AUDIENCE);
        registry.add("registry.consent-source.edevlet-bridge-enabled", () -> "true");
    }

    @AfterAll
    static void stopJwksServer() {
        if (jwksServer != null) {
            jwksServer.stop(0);
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void authenticatesEdevletBridgeAndPrincipalRoleEndToEndAndRejectsDriverSpoof() throws Exception {
        String tenant = "tr-src-auth-" + UUID.randomUUID().toString().substring(0, 6);
        String adminTok = mint("svc-admin", tenant, "ADMIN", "ev:consent:write consent:sources:write");
        String bridgeTok = mint("svc-edevlet", tenant, "EDEVLET_BRIDGE",
                "consent:sources:write consent:sources:read consent:decisions:evaluate");
        String driverTok = mint("drv_driver_1", tenant, "DRIVER", "consent:sources:write");

        mockMvc.perform(get("/v1/consent-sources/status").header("X-Tenant-Id", tenant))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/v1/consent-sources/status")
                        .header("Authorization", "Bearer " + bridgeTok)
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.edevletBridgeEnabled").value(true));

        mockMvc.perform(post("/api/v1/safeguards")
                        .header("Authorization", "Bearer " + adminTok)
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "hubId", "hubject",
                                "mechanism", SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(),
                                "contractReference", "SCC-2026-TR",
                                "status", SafeguardStatus.ACTIVE.name(),
                                "effectiveFrom", Instant.now().minusSeconds(60).toString(),
                                "expiresAt", Instant.now().plusSeconds(86400).toString()))))
                .andExpect(status().isCreated());

        // DRIVER cannot forge EDEVLET_BRIDGE source attribution
        mockMvc.perform(post("/v1/consent-sources/events")
                        .header("Authorization", "Bearer " + driverTok)
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "sourceEventId", "spoof-evt-1",
                                "source", "EDEVLET_BRIDGE",
                                "action", "GRANT",
                                "driverRef", "drv_driver_1",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SOURCE_ROLE_FORBIDDEN"));

        // EDEVLET_BRIDGE role passes BearerJwtAuthFilter AND TenantRequestResolver end-to-end
        mockMvc.perform(post("/v1/consent-sources/events")
                        .header("Authorization", "Bearer " + bridgeTok)
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "sourceEventId", "bridge-evt-1",
                                "source", "EDEVLET_BRIDGE",
                                "action", "GRANT",
                                "driverRef", "drv_driver_1",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC",
                                "dataCategories", Set.of("OCPI_TOKEN_UID")))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.source").value("EDEVLET_BRIDGE"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        // BOLA/IDOR: DRIVER cannot target another driver's consent on /v1/consent-sources/events
        mockMvc.perform(post("/v1/consent-sources/events")
                        .header("Authorization", "Bearer " + driverTok)
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "sourceEventId", "idor-evt-1",
                                "source", "MOBILE_APP",
                                "action", "REVOKE",
                                "driverRef", "drv_other_victim",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));

        // Direct /api/v1/grants cannot bypass EDEVLET_BRIDGE role check
        mockMvc.perform(post("/api/v1/grants")
                        .header("Authorization", "Bearer " + mint("drv_driver_1", tenant, "DRIVER", "ev:consent:write"))
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_driver_1",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC",
                                "source", "EDEVLET_BRIDGE",
                                "dataCategories", Set.of("OCPI_TOKEN_UID")))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SOURCE_ROLE_FORBIDDEN"));
    }

    private static String mint(String sub, String tenant, String role, String scope) throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(sub)
                .issuer(ISSUER)
                .audience(AUDIENCE)
                .issueTime(Date.from(now))
                .notBeforeTime(Date.from(now.minusSeconds(10)))
                .expirationTime(Date.from(now.plusSeconds(300)))
                .claim("tenant_id", tenant)
                .claim("principal_role", role)
                .claim("scope", scope)
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKey.getKeyID()).build(),
                claims);
        jwt.sign(new RSASSASigner(signingKey));
        return jwt.serialize();
    }
}
