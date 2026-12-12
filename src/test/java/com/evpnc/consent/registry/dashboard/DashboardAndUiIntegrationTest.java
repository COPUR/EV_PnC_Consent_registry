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
import com.evpnc.consent.registry.dashboard.config.DashboardProperties;
import com.evpnc.consent.registry.dataact.DataActShare;
import com.evpnc.consent.registry.dataact.JdbcDataActShareRepository;
import com.evpnc.consent.registry.eudi.EudiPidBinding;
import com.evpnc.consent.registry.eudi.JdbcEudiIdentityRepository;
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
    private JdbcDataActShareRepository dataActRepository;

    @Autowired
    private JdbcEudiIdentityRepository eudiRepository;

    @Autowired
    private DashboardProperties dashboardProperties;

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
    void enforcesBearerJwtScopesAntiSpoofingBolaIdorAndSecurityHeaders() throws Exception {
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

        // 2. alg=none / missing sub / missing role+spoofed X-Principal-Role / tenant mismatch
        String algNone = new PlainJWT(new JWTClaimsSet.Builder()
                .issuer(ISSUER).subject("drv_pnc_001").audience(List.of(AUDIENCE))
                .claim("tenant_id", tenant).build()).serialize();
        mockMvc.perform(get("/api/v1/dashboard/summary")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + algNone))
                .andExpect(status().isUnauthorized());

        String missingSubJwt = mintJwt(null, tenant, "ADMIN", "ev:consent:read ev:consent:write");
        mockMvc.perform(get("/api/v1/dashboard/summary")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Id", "spoofed_admin")
                        .header("Authorization", "Bearer " + missingSubJwt))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_ID_MISSING"));

        // Omitting principal_role/role + spoofing X-Principal-Role: ADMIN defaults to DRIVER (403)
        String rolelessJwt = mintJwt("drv_pnc_001", tenant, null, "ev:consent:read ev:consent:write");
        mockMvc.perform(get("/api/v1/metrics")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "ADMIN")
                        .header("Authorization", "Bearer " + rolelessJwt))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_AUTHORIZED"));
        mockMvc.perform(post("/api/v1/propagation/dispatch")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "ADMIN")
                        .header("Authorization", "Bearer " + rolelessJwt))
                .andExpect(status().isForbidden());

        // Local OIDC issuer operator token (full operator scopes, no principal_role) works for operator & propagation
        String localOidcOperatorJwt = mintJwt(
                "operator",
                tenant,
                null,
                "consent:decisions:evaluate consent:grants:write consent:receipts:read consent:projections:write");
        mockMvc.perform(get("/api/v1/metrics")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("Authorization", "Bearer " + localOidcOperatorJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availabilityPct").isNumber());
        mockMvc.perform(get("/api/v1/dashboard/summary")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + localOidcOperatorJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.kpis").isArray());
        mockMvc.perform(post("/v1/propagation/dispatch")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("Authorization", "Bearer " + localOidcOperatorJwt))
                .andExpect(status().isOk());
        mockMvc.perform(get("/v1/propagation/tasks")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + localOidcOperatorJwt))
                .andExpect(status().isOk());

        String otherTenantToken = mintJwt("op_01", tenant + "-other", "ADMIN", "ev:consent:read ev:consent:write");
        mockMvc.perform(get("/api/v1/dashboard/summary")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + otherTenantToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_MISMATCH"));

        // 3. Read-only scope cannot execute mutating PUT wallet-caps
        String readOnlyToken = mintJwt("drv_pnc_001", tenant, "DRIVER", "ev:consent:read");
        mockMvc.perform(put("/api/v1/driver/wallet-caps/wallet-ae-xbk-0091")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + readOnlyToken)
                        .header("Idempotency-Key", "req-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"perSessionCapAed\":160,\"monthlyCapAed\":1200,\"autoChargeEnabled\":true}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_SCOPE"));

        // 4. DRIVER RBAC & intra-tenant BOLA / IDOR checks
        String driver1Token = mintJwt("drv_pnc_001", tenant, "DRIVER", "ev:consent:read ev:consent:write");
        // Operator telemetry endpoints reject DRIVER
        mockMvc.perform(get("/api/v1/metrics")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + driver1Token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_AUTHORIZED"));
        mockMvc.perform(get("/api/v1/telemetry/chargers/freshness")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + driver1Token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_AUTHORIZED"));

        // DRIVER summary strictly filters sessions to own driverRef and hides flakyTests
        MvcResult driverSummaryRes = mockMvc.perform(get("/api/v1/dashboard/summary")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + driver1Token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode driverSummary = objectMapper.readTree(driverSummaryRes.getResponse().getContentAsString());
        assertThat(driverSummary.get("sessions").size()).isGreaterThan(0);
        for (JsonNode sess : driverSummary.get("sessions")) {
            assertThat(sess.get("driverRef").asText()).isEqualTo("drv_pnc_001");
        }
        assertThat(driverSummary.get("testHealth").get("flakyTests").size()).isZero();

        // DRIVER can read own wallet (drv_pnc_001 -> wallet-ae-xbk-0091) but receives 403 on drv_pnc_002 wallet
        mockMvc.perform(get("/api/v1/driver/wallet-caps/wallet-ae-xbk-0091")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + driver1Token))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/driver/wallet-caps/wallet-tr-evp-0042")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + driver1Token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));
        mockMvc.perform(put("/api/v1/driver/wallet-caps/wallet-tr-evp-0042")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + driver1Token)
                        .header("Idempotency-Key", "req-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"perSessionCapAed\":90,\"monthlyCapAed\":900,\"autoChargeEnabled\":false}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));

        // 5. Static UI & public actuator health routes emit strict 'unsafe-inline'-free CSP & headers without auth
        assertSecurityHeaders(mockMvc.perform(head("/"))).andExpect(status().isOk());
        assertSecurityHeaders(mockMvc.perform(get("/"))).andExpect(status().isOk());
        assertSecurityHeaders(mockMvc.perform(get("/index.html"))).andExpect(status().isOk());
        assertSecurityHeaders(mockMvc.perform(get("/app.js"))).andExpect(status().isOk());
        assertSecurityHeaders(mockMvc.perform(get("/favicon.svg"))).andExpect(status().isOk());
        assertSecurityHeaders(mockMvc.perform(get("/actuator/health"))).andExpect(status().isOk());
    }

    @Test
    void returnsKpisMetricsChargersPersistentWalletCapsAndLiveRevocationUpdates() throws Exception {
        String tenant = "tenant-dash-ops-" + UUID.randomUUID().toString().substring(0, 8);
        TenantId tenantId = TenantId.of(tenant);
        String adminToken = mintJwt("ops-admin-01", tenant, "ADMIN", "ev:consent:read ev:consent:write");

        readModelService.seedDryRunTenant(tenantId);

        // 1. Dashboard summary with EV-KPI-01..05, real DataAct/EUDI counts, and P1-23 testHealth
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
                .andExpect(jsonPath("$.contractSummary.activeGrantsCount").value(9))
                .andExpect(jsonPath("$.contractSummary.dataActConsentsCount").value(3))
                .andExpect(jsonPath("$.contractSummary.eudiPidBindingsCount").value(1))
                .andExpect(jsonPath("$.testHealth.lastCiResult").value("PASS"))
                .andExpect(jsonPath("$.testHealth.measuredCoveragePct").isNumber());

        // 2. /v1/ alias parity on metrics & freshness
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

        // 3. Persistent wallet caps validation, mandatory Idempotency-Key, non-zero traceparent, replay & conflict
        String capPath = "/api/v1/driver/wallet-caps/wallet-ae-xbk-0091";
        String capIdem = "req-" + UUID.randomUUID();
        String validTraceparent = "00-11223344556677889900aabbccddeeff-1122334455667788-01";
        String zeroTraceparent = "00-00000000000000000000000000000000-0000000000000000-01";
        String validCapBody = """
                {"perSessionCapAed":180.00,"monthlyCapAed":1400.00,"autoChargeEnabled":true}
                """;

        mockMvc.perform(put(capPath)
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("Idempotency-Key", "ab")
                        .header("traceparent", validTraceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validCapBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_INVALID"));

        mockMvc.perform(put(capPath)
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("Idempotency-Key", capIdem)
                        .header("traceparent", validTraceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"perSessionCapAed":2500.00,"monthlyCapAed":1400.00,"autoChargeEnabled":true}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WALLET_CAP_LIMIT_INVALID"));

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

        // 4. Live revocations across Grant, Data Act share, and EUDI PID binding decrement summary counts immediately
        String grantsBody = mockMvc.perform(get("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode grants = objectMapper.readTree(grantsBody);
        String activeGrantId = "";
        for (JsonNode g : grants) {
            if ("ACTIVE".equals(g.get("status").asText())) {
                activeGrantId = g.get("grantId").asText();
                break;
            }
        }
        assertThat(activeGrantId).isNotBlank();

        mockMvc.perform(post("/api/v1/grants/" + activeGrantId + "/revoke")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("Idempotency-Key", "req-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reasonCode\":\"DPO_ORDER\","
                                + "\"initiatedBy\":\"ADMIN\",\"reasonDetail\":\"CON-41 live count verify\"}"))
                .andExpect(status().isOk());

        List<DataActShare> shares = dataActRepository.findShares(tenantId, null);
        assertThat(shares).hasSize(3);
        dataActRepository.saveShare(shares.getFirst().revoke("live_test_revoke", Instant.now()));

        List<EudiPidBinding> bindings = eudiRepository.findBindings(tenantId, null);
        assertThat(bindings).hasSize(1);
        eudiRepository.saveBinding(bindings.getFirst().revoke("live_pid_revoke", Instant.now()));

        mockMvc.perform(get("/api/v1/dashboard/summary")
                        .header("X-Tenant-Id", tenant)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contractSummary.activeGrantsCount").value(8))
                .andExpect(jsonPath("$.contractSummary.revokedGrantsCount").value(2))
                .andExpect(jsonPath("$.contractSummary.dataActConsentsCount").value(2))
                .andExpect(jsonPath("$.contractSummary.eudiPidBindingsCount").value(0));

        // Exercise DashboardProperties configuration setters/getters
        DashboardProperties propsCheck = new DashboardProperties();
        propsCheck.setDryRunSeed(true);
        propsCheck.setDryRunMode(false);
        propsCheck.setPublishingEnabled(true);
        propsCheck.setDryRunTenantId("tenant-check");
        propsCheck.setLastCiResult("FAIL");
        propsCheck.setMeasuredCoveragePct(90.5d);
        propsCheck.setUnitTestsCount(10);
        propsCheck.setIntegrationTestsCount(5);
        propsCheck.setRegressionTestsCount(2);
        propsCheck.setFlakyTests(List.of("FlakyExampleTest"));
        assertThat(propsCheck.isDryRunSeed()).isTrue();
        assertThat(propsCheck.getDryRunTenantId()).isEqualTo("tenant-check");
        assertThat(propsCheck.getFlakyTests()).containsExactly("FlakyExampleTest");
        assertThat(dashboardProperties.getLastCiResult()).isEqualTo("PASS");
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
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .audience(List.of(AUDIENCE))
                .claim("tenant_id", tenantId)
                .claim("scope", scope)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)));
        if (subject != null) {
            builder.subject(subject);
        }
        if (role != null) {
            builder.claim("principal_role", role);
        }
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(rsaKey.getKeyID()).build(), builder.build());
        jwt.sign(new RSASSASigner(rsaKey));
        return jwt.serialize();
    }
}
