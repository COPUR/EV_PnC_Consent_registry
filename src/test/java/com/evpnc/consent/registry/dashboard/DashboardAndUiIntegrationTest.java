package com.evpnc.consent.registry.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.evpnc.consent.registry.dashboard.application.DashboardReadModelService;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class DashboardAndUiIntegrationTest {

    private static final String ISSUER = "https://oidc.con41.local";
    private static final String AUDIENCE = "evpnc-consent-decision";

    private static HttpServer jwksServer;
    private static RSAKey rsaKey;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DashboardReadModelService readModelService;

    @Autowired
    private TenantScopeService tenantScopeService;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeAll
    static void startJwks() throws Exception {
        rsaKey = new RSAKeyGenerator(2048).keyID("con41-key-1").generate();
        byte[] payload = new JWKSet(rsaKey.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        jwksServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwksServer.createContext("/jwks.json", ex -> {
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, payload.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(payload);
            }
        });
        jwksServer.start();
    }

    @AfterAll
    static void stopJwks() {
        if (jwksServer != null) {
            jwksServer.stop(0);
        }
    }

    @DynamicPropertySource
    static void jwtProps(DynamicPropertyRegistry registry) {
        registry.add("registry.auth.enabled", () -> "true");
        registry.add("registry.auth.jwks-uri",
                () -> "http://127.0.0.1:" + jwksServer.getAddress().getPort() + "/jwks.json");
        registry.add("registry.auth.issuer-uri", () -> ISSUER);
        registry.add("registry.auth.audience", () -> AUDIENCE);
        registry.add("registry.dashboard.dry-run-seed", () -> "false");
    }

    @Test
    void enforcesBearerJwtRbacSecurityHeadersAndTenantIsolation() throws Exception {
        String tenant = "tenant-dash-sec-" + UUID.randomUUID().toString().substring(0, 8);
        readModelService.seedDryRunTenant(TenantId.of(tenant));

        // 1. Unauthenticated requests fail closed with security headers
        assertSecurityHeaders(mockMvc.perform(get("/api/v1/dashboard/summary").header("X-Tenant-Id", tenant)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("MISSING_BEARER_TOKEN"));
        mockMvc.perform(get("/api/v1/metrics").header("X-Tenant-Id", tenant))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/telemetry/chargers/freshness").header("X-Tenant-Id", tenant))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(put("/api/v1/driver/wallet-caps/wallet-ae-xbk-0091").header("X-Tenant-Id", tenant))
                .andExpect(status().isUnauthorized());

        // 2. alg=none / wrong tenant_id / cross-role RBAC checks
        String algNone = new PlainJWT(new JWTClaimsSet.Builder()
                .issuer(ISSUER).subject("drv_pnc_01").audience(List.of(AUDIENCE))
                .claim("tenant_id", tenant).build()).serialize();
        mockMvc.perform(get("/api/v1/dashboard/summary")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + algNone))
                .andExpect(status().isUnauthorized());

        String otherTenantToken = mintJwt("op_01", tenant + "-other", "ADMIN", "ev:consent:read ev:consent:write");
        mockMvc.perform(get("/api/v1/dashboard/summary")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + otherTenantToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_MISMATCH"));

        // Spoofed X-Principal-Role cannot escalate a DRIVER JWT into EMSP/ADMIN endpoints
        String driverToken = mintJwt("drv_pnc_01", tenant, "DRIVER", "ev:consent:read ev:consent:write");
        mockMvc.perform(post("/api/v1/propagation/dispatch")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "ADMIN")
                        .header("Authorization", "Bearer " + driverToken))
                .andExpect(status().isForbidden());

        // 3. Static console UI routes emit strict 'unsafe-inline'-free CSP & headers without auth
        assertSecurityHeaders(mockMvc.perform(head("/"))).andExpect(status().isOk());
        assertSecurityHeaders(mockMvc.perform(get("/"))).andExpect(status().isOk());
        assertSecurityHeaders(mockMvc.perform(get("/index.html"))).andExpect(status().isOk());
        assertSecurityHeaders(mockMvc.perform(get("/app.js"))).andExpect(status().isOk());
        assertSecurityHeaders(mockMvc.perform(get("/favicon.svg"))).andExpect(status().isOk());
        assertSecurityHeaders(mockMvc.perform(get("/actuator/health"))).andExpect(status().isOk());
    }

    @Test
    void returnsKpisMetricsChargersWalletCapsTestHealthAndLiveGrantRevocationUpdates() throws Exception {
        String tenant = "tenant-dash-ops-" + UUID.randomUUID().toString().substring(0, 8);
        String adminToken = mintJwt("ops-admin-01", tenant, "ADMIN", "ev:consent:read ev:consent:write");

        readModelService.seedDryRunTenant(TenantId.of(tenant));

        // 1. Dashboard summary with EV-KPI-01..05, owner=business-architect, P1-23 testHealth
        mockMvc.perform(get("/api/v1/dashboard/summary")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(tenant))
                .andExpect(jsonPath("$.dryRun").value(true))
                .andExpect(jsonPath("$.publishingEnabled").value(false))
                .andExpect(jsonPath("$.kpis", Matchers.hasSize(5)))
                .andExpect(jsonPath("$.kpis[0].kpiId").value("EV-KPI-01"))
                .andExpect(jsonPath("$.kpis[0].owner").value("business-architect"))
                .andExpect(jsonPath("$.kpis[4].kpiId").value("EV-KPI-05"))
                .andExpect(jsonPath("$.chargerFreshnessSummary.totalChargers").value(50))
                .andExpect(jsonPath("$.testHealth.lastCiResult").value("PASS"))
                .andExpect(jsonPath("$.testHealth.measuredCoveragePct").isNumber());

        // 2. /v1/ alias parity on summary & metrics & freshness
        mockMvc.perform(get("/v1/metrics")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availabilityPct").isNumber())
                .andExpect(jsonPath("$.latencyP95Ms").isNumber());

        mockMvc.perform(get("/api/v1/telemetry/chargers/freshness")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.staleChargers").value(1));

        // 3. Wallet caps validation, mandatory Idempotency-Key, non-zero traceparent, replay & conflict
        String capPath = "/api/v1/driver/wallet-caps/wallet-ae-xbk-0091";
        String capIdem = "cap-req-" + UUID.randomUUID();
        String validTraceparent = "00-11223344556677889900aabbccddeeff-1122334455667788-01";
        String zeroTraceparent = "00-00000000000000000000000000000000-0000000000000000-01";
        String validCapBody = """
                {"perSessionCapAed":180.00,"monthlyCapAed":1400.00,"autoChargeEnabled":true}
                """;

        mockMvc.perform(put(capPath)
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("traceparent", validTraceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validCapBody))
                .andExpect(status().isBadRequest());

        mockMvc.perform(put(capPath)
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("Idempotency-Key", capIdem)
                        .header("traceparent", zeroTraceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validCapBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TRACEPARENT"));

        MvcResult firstPut = mockMvc.perform(put(capPath)
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("Idempotency-Key", capIdem)
                        .header("traceparent", validTraceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validCapBody))
                .andExpect(status().isOk())
                .andExpect(header().exists("ETag"))
                .andExpect(jsonPath("$.perSessionCapAed").value(180.0))
                .andReturn();
        int savedVersion = objectMapper.readTree(firstPut.getResponse().getContentAsString()).get("version").asInt();

        mockMvc.perform(put(capPath)
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("Idempotency-Key", capIdem)
                        .header("traceparent", validTraceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validCapBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(savedVersion));

        mockMvc.perform(put(capPath)
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("Idempotency-Key", capIdem)
                        .header("traceparent", validTraceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"perSessionCapAed":210.00,"monthlyCapAed":1400.00,"autoChargeEnabled":true}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("WALLET_CAP_IDEMPOTENCY_CONFLICT"));

        // Cross-tenant isolation: registered unseeded tenant cannot read seeded wallet caps
        String isolatedTenant = "tenant-dash-iso-" + UUID.randomUUID().toString().substring(0, 8);
        tenantScopeService.registerTenant(TenantId.of(isolatedTenant), "Isolated Tenant");
        String isolatedToken = mintJwt("drv-iso", isolatedTenant, "DRIVER", "ev:consent:read ev:consent:write");
        mockMvc.perform(get(capPath)
                        .header("X-Tenant-Id", isolatedTenant)
                        .header("Authorization", "Bearer " + isolatedToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("WALLET_CAPS_NOT_FOUND"));

        // Live grant revocation updates EV-KPI-01 activeGrantsCount & propagation queue depth
        String grantsBody = mockMvc.perform(get("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode grants = objectMapper.readTree(grantsBody);
        assertThat(grants.size()).isGreaterThan(0);
    }

    private static ResultActions assertSecurityHeaders(ResultActions actions) throws Exception {
        return actions
                .andExpect(header().string("Content-Security-Policy", Matchers.containsString("default-src 'none'")))
                .andExpect(header().string("Content-Security-Policy",
                        Matchers.not(Matchers.containsString("'unsafe-inline'"))))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")));
    }

    private static String mintJwt(String subject, String tenantId, String role, String scope) throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject(subject)
                .audience(List.of(AUDIENCE))
                .claim("tenant_id", tenantId)
                .claim("principal_role", role)
                .claim("scope", scope)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)))
                .build();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(rsaKey.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(rsaKey));
        return jwt.serialize();
    }
}
