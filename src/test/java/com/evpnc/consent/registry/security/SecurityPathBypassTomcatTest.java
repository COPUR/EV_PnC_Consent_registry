package com.evpnc.consent.registry.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.evpnc.consent.registry.dashboard.application.DashboardReadModelService;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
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
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class SecurityPathBypassTomcatTest {

    private static final String ISSUER = "https://oidc.con41-sec.local";
    private static final String AUDIENCE = "evpnc-consent-decision";

    private static HttpServer jwksServer;
    private static RSAKey rsaKey;

    @LocalServerPort
    private int port;

    @Autowired
    private DashboardReadModelService readModelService;

    @Autowired
    private TenantRequestResolver strictResolver;

    @BeforeAll
    static void startJwks() throws Exception {
        rsaKey = new RSAKeyGenerator(2048).keyID("sec-kid-1").generate();
        byte[] body = new JWKSet(rsaKey.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        jwksServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwksServer.createContext("/jwks.json", ex -> {
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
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
    }

    @Test
    void tomcatRejectsPercentEncodedAndMatrixParamAuthScopeAndRoleBypasses() throws Exception {
        String tenant = "tenant-sec-" + UUID.randomUUID().toString().substring(0, 8);
        readModelService.seedDryRunTenant(TenantId.of(tenant));
        HttpClient http = HttpClient.newHttpClient();

        for (String path : new String[] {
                "/%61pi/v1/metrics",
                "/api;x=1/v1/metrics",
                "/%761/dashboard/summary",
                "/v1;x=1/dashboard/summary",
                "//api/v1/metrics"
        }) {
            HttpResponse<String> resp = http.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + path))
                    .header("X-Tenant-Id", tenant)
                    .header("X-Principal-Id", "spoofed-admin")
                    .header("X-Principal-Tenant-Id", tenant)
                    .header("X-Principal-Role", "ADMIN")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(resp.statusCode()).as("Unauthenticated GET %s must fail closed", path).isEqualTo(401);
        }

        for (String putPath : new String[] {
                "/%61pi/v1/driver/wallet-caps/wallet-ae-xbk-0091",
                "/api;x=1/v1/driver/wallet-caps/wallet-ae-xbk-0091"
        }) {
            HttpResponse<String> resp = http.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + putPath))
                    .header("X-Tenant-Id", tenant)
                    .header("X-Principal-Id", "drv_pnc_001")
                    .header("X-Principal-Tenant-Id", tenant)
                    .header("X-Principal-Role", "DRIVER")
                    .header("Idempotency-Key", "sec-test-" + UUID.randomUUID())
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(
                            "{\"perSessionCapAed\":999,\"monthlyCapAed\":9999,\"autoChargeEnabled\":true}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertThat(resp.statusCode()).as("Unauthenticated PUT %s must fail closed", putPath).isEqualTo(401);
        }

        String openidToken = mintJwt("drv_pnc_001", tenant, "DRIVER", "openid");
        for (String driverPath : new String[] {
                "/api/v1/%64river/wallet-caps/wallet-ae-xbk-0091",
                "/api/v1/driver;x=1/wallet-caps/wallet-ae-xbk-0091",
                "/api/v1/%6d%65trics",
                "/api/v1/grants",
                "/api/v1/propagation/tasks"
        }) {
            HttpResponse<String> resp = http.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + driverPath))
                    .header("Authorization", "Bearer " + openidToken)
                    .header("X-Tenant-Id", tenant)
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(resp.statusCode()).as("Insufficient scope GET %s must fail", driverPath).isEqualTo(403);
        }

        String scopelessToken = mintJwt("op-scopeless", tenant, "EMSP_SERVICE", null);
        for (String getPath : new String[] {
                "/v1/grants",
                "/api/v1/propagation/tasks",
                "/api/v1/dashboard/summary"
        }) {
            HttpResponse<String> resp = http.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + getPath))
                    .header("Authorization", "Bearer " + scopelessToken)
                    .header("X-Tenant-Id", tenant)
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(resp.statusCode()).as("Scopeless JWT GET %s must fail closed", getPath).isEqualTo(403);
        }
        for (String postPath : new String[] {
                "/api/v1/grants",
                "/api/v1/propagation/dispatch"
        }) {
            HttpResponse<String> resp = http.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + postPath))
                    .header("Authorization", "Bearer " + scopelessToken)
                    .header("X-Tenant-Id", tenant)
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertThat(resp.statusCode()).as("Scopeless JWT POST %s must fail closed", postPath).isEqualTo(403);
        }

        HttpResponse<String> traversalResp = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/../v1/metrics"))
                .header("Authorization", "Bearer " + openidToken)
                .header("X-Tenant-Id", tenant)
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(traversalResp.statusCode())
                .as("Path traversal segment must be rejected")
                .isEqualTo(400);

        HttpResponse<String> forwardedResp = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/metrics"))
                .header("X-Forwarded-Prefix", "/actuator/health")
                .header("X-Tenant-Id", tenant)
                .header("X-Principal-Role", "ADMIN")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(forwardedResp.statusCode())
                .as("X-Forwarded-Prefix spoofing must still require Bearer JWT")
                .isEqualTo(401);

        String rolelessProjectionToken = mintJwt("svc-proj", tenant, null, "consent:projections:write");
        for (String propPath : new String[] {
                "/api/v1/%70ropagation/dispatch",
                "/api/v1/propagation;x=1/dispatch"
        }) {
            HttpResponse<String> resp = http.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + propPath))
                    .header("Authorization", "Bearer " + rolelessProjectionToken)
                    .header("X-Tenant-Id", tenant)
                    .header("X-Principal-Id", "spoofed")
                    .header("X-Principal-Role", "ADMIN")
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertThat(resp.statusCode()).as("Delegation spoofing POST %s must fail", propPath).isEqualTo(403);
        }
    }

    @Test
    void tenantResolverFailsClosedWhenAuthEnabledWithoutVerifiedClaims() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Tenant-Id", "tenant-strict");
        headers.add("X-Principal-Id", "spoofed-admin");
        headers.add("X-Principal-Role", "ADMIN");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        try {
            assertThatThrownBy(() -> strictResolver.resolve(headers))
                    .isInstanceOf(DomainException.class)
                    .extracting(ex -> ((DomainException) ex).getErrorKind())
                    .isEqualTo(ErrorKind.UNAUTHORIZED);
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    private static String mintJwt(String subject, String tenantId, String role, String scope) throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .audience(AUDIENCE)
                .subject(subject)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)))
                .claim("tenant_id", tenantId)
                .claim("scope", scope);
        if (role != null) {
            builder.claim("principal_role", role);
        }
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("sec-kid-1").build(),
                builder.build());
        jwt.sign(new RSASSASigner(rsaKey));
        return jwt.serialize();
    }
}
