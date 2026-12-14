package com.evpnc.consent.registry.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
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
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.ObjectMapper;

class BearerJwtAuthFilterTest {

    private static final String ISSUER = "http://localhost:18100";
    private static final String AUDIENCE = "evpnc-consent-decision";

    private HttpServer jwksServer;
    private RSAKey rsaKey;
    private RSAKey rotatedKey;
    private volatile int jwksStatus = 200;
    private final AtomicInteger jwksRequests = new AtomicInteger();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Clock fixedClock = Clock.fixed(Instant.parse("2026-12-05T12:00:00Z"), ZoneOffset.UTC);

    @BeforeEach
    void setUp() throws Exception {
        rsaKey = new RSAKeyGenerator(2048).keyID("key-1").generate();
        rotatedKey = new RSAKeyGenerator(2048).keyID("key-2").generate();
        byte[] payload = new JWKSet(rsaKey.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        jwksServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwksServer.createContext("/jwks.json", ex -> {
            jwksRequests.incrementAndGet();
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(jwksStatus, jwksStatus == 200 ? payload.length : 0);
            try (OutputStream os = ex.getResponseBody()) {
                if (jwksStatus == 200) {
                    os.write(payload);
                }
            }
        });
        jwksServer.start();
    }

    @AfterEach
    void tearDown() {
        jwksServer.stop(0);
    }

    @Test
    void enforcesDisabledBypassAndRejectsInvalidTokens() throws Exception {
        BearerJwtAuthFilter disabled = newFilter(false, jwksUrl());
        assertThat(disabled.shouldNotFilter(new MockHttpServletRequest("GET", "/actuator/health"))).isTrue();
        assertThat(disabled.shouldNotFilter(new MockHttpServletRequest("GET", "/v1/grants"))).isFalse();
        MockHttpServletResponse pass = new MockHttpServletResponse();
        MockFilterChain passChain = new MockFilterChain();
        disabled.doFilter(new MockHttpServletRequest("GET", "/v1/grants"), pass, passChain);
        assertThat(passChain.getRequest()).isNotNull();

        BearerJwtAuthFilter filter = newFilter(true, jwksUrl());
        assertStatus(filter, req(null), 401);
        assertStatus(filter, req("Bearer   "), 401);
        assertStatus(filter, req("Bearer " + new PlainJWT(baseClaims().build()).serialize()), 401);

        byte[] hmac = new byte[32];
        new SecureRandom().nextBytes(hmac);
        SignedJWT hs256 = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), baseClaims().build());
        hs256.sign(new MACSigner(hmac));
        assertStatus(filter, req("Bearer " + hs256.serialize()), 401);

        RSAKey wrongKey = new RSAKeyGenerator(2048).keyID("key-1").generate();
        assertStatus(filter, req("Bearer " + sign(wrongKey, baseClaims().build())), 401);
        Instant now = fixedClock.instant();
        assertStatus(filter, req("Bearer " + sign(rsaKey,
                baseClaims().expirationTime(Date.from(now.minusSeconds(120))).build())), 401);
        assertStatus(filter, req("Bearer " + sign(rsaKey,
                baseClaims().notBeforeTime(Date.from(now.plusSeconds(120))).build())), 401);
        assertStatus(filter, req("Bearer " + sign(rsaKey, baseClaims().issuer("http://bad").build())), 401);
        assertStatus(filter, req("Bearer " + sign(rsaKey, baseClaims().audience(List.of("bad")).build())), 401);
        assertStatus(new BearerJwtAuthFilter(objectMapper, fixedClock, true, jwksUrl(), "", AUDIENCE, 60L),
                req("Bearer " + sign(rsaKey, baseClaims().build())), 401);
        assertStatus(new BearerJwtAuthFilter(objectMapper, fixedClock, true, jwksUrl(), ISSUER, "", 60L),
                req("Bearer " + sign(rsaKey, baseClaims().build())), 401);
        assertStatus(newFilter(true, ""), req("Bearer " + sign(rsaKey, baseClaims().build())), 401);

        jwksStatus = 500;
        assertStatus(newFilter(true, jwksUrl()), req("Bearer " + sign(rsaKey, baseClaims().build())), 401);
    }

    @Test
    void enforcesTenantMatchCachesJwksAndRejectsUnknownKidInCooldown() throws Exception {
        BearerJwtAuthFilter filter = newFilter(true, jwksUrl());
        String valid = sign(rsaKey, baseClaims().build());

        MockHttpServletRequest mismatch = req("Bearer " + valid);
        mismatch.addHeader("X-Tenant-Id", "tr-other");
        assertStatus(filter, mismatch, 403);

        Instant now = fixedClock.instant();
        String missingTenantToken = sign(rsaKey, new JWTClaimsSet.Builder()
                .subject("operator").issuer(ISSUER).audience(AUDIENCE)
                .issueTime(Date.from(now)).notBeforeTime(Date.from(now.minusSeconds(10)))
                .expirationTime(Date.from(now.plusSeconds(600))).build());
        MockHttpServletRequest missingTenantReq = req("Bearer " + missingTenantToken);
        missingTenantReq.addHeader("X-Tenant-Id", "tr-evpnc-emsp-01");
        assertStatus(filter, missingTenantReq, 403);
        assertStatus(filter, req("Bearer " + missingTenantToken), 403);

        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest ok = req("Bearer " + valid);
            ok.addHeader("X-Tenant-Id", "TR-EVPNC-EMSP-01");
            MockFilterChain chain = new MockFilterChain();
            filter.doFilter(ok, new MockHttpServletResponse(), chain);
            assertThat(chain.getRequest()).isNotNull();
        }
        assertThat(jwksRequests.get()).isEqualTo(1);
        assertStatus(filter, req("Bearer " + sign(rotatedKey, baseClaims().build())), 401);

        JWTClaimsSet scopelessClaims = new JWTClaimsSet.Builder()
                .subject("operator").issuer(ISSUER).audience(AUDIENCE)
                .issueTime(Date.from(now)).notBeforeTime(Date.from(now.minusSeconds(10)))
                .expirationTime(Date.from(now.plusSeconds(600)))
                .claim("tenant_id", "tr-evpnc-emsp-01").build();
        assertStatus(filter, req("Bearer " + sign(rsaKey, scopelessClaims)), 403);
    }

    @Test
    void enforcesAuthScopeRbacAndTenantOnConsentSourceRoutes() throws Exception {
        BearerJwtAuthFilter filter = newFilter(true, jwksUrl());
        assertStatusPath(filter, "POST", "/v1/consent-sources/events", null, "tr-evpnc-emsp-01", 401);

        JWTClaimsSet badScope = baseClaims().claim("scope", "ev:consent:read").claim("role", "EDEVLET_BRIDGE").build();
        assertStatusPath(filter, "POST", "/v1/consent-sources/events", "Bearer " + sign(rsaKey, badScope),
                "tr-evpnc-emsp-01", 403);

        JWTClaimsSet noRole = baseClaims().claim("scope", "consent:sources:write").build();
        assertStatusPath(filter, "POST", "/v1/consent-sources/events", "Bearer " + sign(rsaKey, noRole),
                "tr-evpnc-emsp-01", 403);

        JWTClaimsSet badRole = baseClaims().claim("scope", "consent:sources:write").claim("role", "VIEWER").build();
        assertStatusPath(filter, "POST", "/v1/consent-sources/events", "Bearer " + sign(rsaKey, badRole),
                "tr-evpnc-emsp-01", 403);

        JWTClaimsSet okClaims = baseClaims()
                .claim("scope", "consent:sources:write")
                .claim("principal_role", "EDEVLET_BRIDGE")
                .build();
        MockHttpServletRequest okReq = new MockHttpServletRequest("POST", "/v1/consent-sources/events");
        okReq.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + sign(rsaKey, okClaims));
        okReq.addHeader("X-Tenant-Id", "tr-evpnc-emsp-01");
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(okReq, new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isNotNull();

        JWTClaimsSet readOk = baseClaims()
                .claim("scope", "consent:sources:read")
                .claim("principal_role", "ADMIN")
                .build();
        MockHttpServletRequest statusReq = new MockHttpServletRequest("GET", "/v1/consent-sources/status");
        statusReq.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + sign(rsaKey, readOk));
        statusReq.addHeader("X-Tenant-Id", "tr-evpnc-emsp-01");
        MockFilterChain statusChain = new MockFilterChain();
        filter.doFilter(statusReq, new MockHttpServletResponse(), statusChain);
        assertThat(statusChain.getRequest()).isNotNull();

        assertStatusPath(filter, "GET", "/v1/consent-sources/status",
                "Bearer " + sign(rsaKey, baseClaims().claim("scope", "consent:decisions:evaluate")
                        .claim("principal_role", "ADMIN").build()),
                "tr-evpnc-emsp-01", 403);
        assertStatusPath(filter, "GET", "/v1/consent-sources/status",
                "Bearer " + sign(rsaKey, baseClaims().claim("scope", "consent:sources:read")
                        .claim("principal_role", "AUDITOR").build()),
                "tr-evpnc-emsp-01", 403);
        assertStatusPath(filter, "GET", "/v1/consent-sources/status",
                "Bearer " + sign(rsaKey, readOk),
                "other-tenant", 403);

        JWTClaimsSet multiRole = baseClaims()
                .claim("principal_role", "DRIVER")
                .claim("role", "ADMIN")
                .claim("roles", List.of("AUDITOR", "EMSP_SERVICE"))
                .claim("authorities", List.of("ROLE_USER"))
                .build();
        assertThat(BearerJwtAuthFilter.extractRoles(multiRole))
                .containsExactly("DRIVER", "ADMIN", "AUDITOR", "EMSP_SERVICE", "ROLE_USER");
        assertThat(BearerJwtAuthFilter.resolvePrimaryRoleClaim(multiRole)).isEqualTo("DRIVER");
    }

    private static void assertStatusPath(BearerJwtAuthFilter filter, String method, String path,
            String auth, String tenant, int expected) throws Exception {
        MockHttpServletRequest r = new MockHttpServletRequest(method, path);
        if (auth != null) {
            r.addHeader(HttpHeaders.AUTHORIZATION, auth);
        }
        if (tenant != null) {
            r.addHeader("X-Tenant-Id", tenant);
        }
        assertStatus(filter, r, expected);
    }

    private BearerJwtAuthFilter newFilter(boolean enabled, String uri) {
        return new BearerJwtAuthFilter(objectMapper, fixedClock, enabled, uri, ISSUER, AUDIENCE, 60L);
    }

    private String jwksUrl() {
        return "http://127.0.0.1:" + jwksServer.getAddress().getPort() + "/jwks.json";
    }

    private JWTClaimsSet.Builder baseClaims() {
        Instant now = fixedClock.instant();
        return new JWTClaimsSet.Builder().subject("operator").issuer(ISSUER).audience(AUDIENCE)
                .issueTime(Date.from(now)).notBeforeTime(Date.from(now.minusSeconds(10)))
                .expirationTime(Date.from(now.plusSeconds(600)))
                .claim("tenant_id", "tr-evpnc-emsp-01")
                .claim("scope", "ev:consent:read");
    }

    private static String sign(RSAKey key, JWTClaimsSet claims) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private static MockHttpServletRequest req(String auth) {
        MockHttpServletRequest r = new MockHttpServletRequest("GET", "/v1/grants");
        if (auth != null) {
            r.addHeader(HttpHeaders.AUTHORIZATION, auth);
        }
        return r;
    }

    private static void assertStatus(BearerJwtAuthFilter filter, MockHttpServletRequest req, int expected)
            throws Exception {
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(req, res, chain);
        assertThat(res.getStatus()).isEqualTo(expected);
        assertThat(res.getContentType()).contains("application/problem+json");
        assertThat(chain.getRequest()).isNull();
    }
}
