package com.evpnc.consent.registry.receipts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class KmsHsmReceiptSignerTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-12T00:00:00Z");

    @Autowired
    private MockMvc mockMvc;

    @Test
    void productionProfileRejectsLocalEphemeralAndIncompleteKmsConfig() {
        Clock clk = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
        ObjectMapper om = new ObjectMapper();
        ReceiptSignerConfiguration cfg = new ReceiptSignerConfiguration();

        assertThatThrownBy(() -> cfg.receiptSignerPort(
                "production", "local-ephemeral", "", "k1", "", 3000L, om, clk))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("local-ephemeral");

        assertThatThrownBy(() -> cfg.receiptSignerPort(
                "production", "kms-http", "ftp://kms.local", "k1", "tok", 3000L, om, clk))
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> cfg.receiptSignerPort(
                "production", "kms-http", "http://127.0.0.1:8080", "  ", "tok", 3000L, om, clk))
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> cfg.receiptSignerPort(
                "production", "kms-http", "http://127.0.0.1:8080", "k1", "  ", 3000L, om, clk))
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> cfg.receiptSignerPort(
                "local", "unknown-mode", "", "k1", "", 3000L, om, clk))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cfg.receiptSignerPort(
                "production", "kms-http", "http://kms.local?q=1", "k1", "tok", 3000L, om, clk))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cfg.receiptSignerPort(
                "production", "kms-http", "http://user@kms.local", "k1", "tok", 3000L, om, clk))
                .isInstanceOf(IllegalStateException.class);
        ReceiptSignerPort kmsPort = cfg.receiptSignerPort(
                "production", "kms-http", "https://kms.evpnc.local/", "k1", "tok", 3000L, om, clk);
        assertThat(kmsPort).isInstanceOf(KmsHsmReceiptSignerAdapter.class);
        assertThat(kmsPort.adapterMode()).isEqualTo("kms-http");
    }

    @Test
    void localEphemeralSupportsKeyRotationAndRejectsTamperedOrUnknownKid() {
        LocalEphemeralReceiptSigner local = new LocalEphemeralReceiptSigner();
        ReceiptSigningService svc = new ReceiptSigningService(local, "http://registry/.well-known/receipt-jwks.json");

        ConsentReceipt r1 = svc.sign(sampleUnsigned("ten-1"), FIXED_NOW);
        assertThat(svc.verify(r1)).isTrue();
        assertThat(r1.jws().kid()).isEqualTo("registry-es256-v1");

        String newKid = local.rotateKey("registry-es256-v2");
        assertThat(newKid).isEqualTo("registry-es256-v2");
        ConsentReceipt r2 = svc.sign(sampleUnsigned("ten-1"), FIXED_NOW.plusSeconds(10));
        assertThat(r2.jws().kid()).isEqualTo("registry-es256-v2");
        assertThat(svc.verify(r1)).isTrue();
        assertThat(svc.verify(r2)).isTrue();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> keys = (List<Map<String, Object>>) local.exportJwks().get("keys");
        assertThat(keys).hasSize(2);
        assertThat(svc.getKeyId()).isEqualTo("registry-es256-v2");
        assertThat(svc.getPublicKey()).isNotNull();
        assertThat(svc.exportJwks()).containsKey("keys");

        ConsentReceipt wrongAlg = new ConsentReceipt(
                r2.schemaVersion(), r2.receiptId(), r2.grantId(), r2.tenantId(), r2.version(), r2.status(),
                r2.language(), r2.jurisdiction(), r2.collectionMethod(), r2.consentTimestamp(), r2.issuedAt(),
                r2.expiresAt(), r2.revokedAt(), r2.piiPrincipal(), r2.piiControllers(), r2.services(),
                r2.safeguard(), r2.sensitivePiiCategoriesIncluded(), r2.privacyNoticeUri(),
                new ConsentReceipt.JwsMetadata("HS256", r2.jws().kid(), r2.jws().typ(),
                        r2.jws().canonicalization(), r2.jws().payloadDigestSha256(),
                        r2.jws().protectedHeader(), r2.jws().signature(), r2.jws().jwksUri(),
                        r2.jws().signedAt()));
        assertThat(svc.verify(wrongAlg)).isFalse();

        ConsentReceipt unknownKid = new ConsentReceipt(
                r2.schemaVersion(), r2.receiptId(), r2.grantId(), r2.tenantId(), r2.version(), r2.status(),
                r2.language(), r2.jurisdiction(), r2.collectionMethod(), r2.consentTimestamp(), r2.issuedAt(),
                r2.expiresAt(), r2.revokedAt(), r2.piiPrincipal(), r2.piiControllers(), r2.services(),
                r2.safeguard(), r2.sensitivePiiCategoriesIncluded(), r2.privacyNoticeUri(),
                new ConsentReceipt.JwsMetadata("ES256", "missing-kid", r2.jws().typ(),
                        r2.jws().canonicalization(), r2.jws().payloadDigestSha256(),
                        r2.jws().protectedHeader(), r2.jws().signature(), r2.jws().jwksUri(),
                        r2.jws().signedAt()));
        assertThat(svc.verify(unknownKid)).isFalse();

        ConsentReceipt tampered = new ConsentReceipt(
                r2.schemaVersion(), r2.receiptId(), r2.grantId(), "other-ten", r2.version(), r2.status(),
                r2.language(), r2.jurisdiction(), r2.collectionMethod(), r2.consentTimestamp(), r2.issuedAt(),
                r2.expiresAt(), r2.revokedAt(), r2.piiPrincipal(), r2.piiControllers(), r2.services(),
                r2.safeguard(), r2.sensitivePiiCategoriesIncluded(), r2.privacyNoticeUri(), r2.jws());
        assertThat(svc.verify(tampered)).isFalse();

        ConsentReceipt tamperedSig = new ConsentReceipt(
                r2.schemaVersion(), r2.receiptId(), r2.grantId(), r2.tenantId(), r2.version(), r2.status(),
                r2.language(), r2.jurisdiction(), r2.collectionMethod(), r2.consentTimestamp(), r2.issuedAt(),
                r2.expiresAt(), r2.revokedAt(), r2.piiPrincipal(), r2.piiControllers(), r2.services(),
                r2.safeguard(), r2.sensitivePiiCategoriesIncluded(), r2.privacyNoticeUri(),
                new ConsentReceipt.JwsMetadata("ES256", r2.jws().kid(), r2.jws().typ(),
                        r2.jws().canonicalization(), r2.jws().payloadDigestSha256(),
                        r2.jws().protectedHeader(),
                        Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[64]),
                        r2.jws().jwksUri(), r2.jws().signedAt()));
        assertThat(svc.verify(tamperedSig)).isFalse();

        ConsentReceipt nullSig = new ConsentReceipt(
                r2.schemaVersion(), r2.receiptId(), r2.grantId(), r2.tenantId(), r2.version(), r2.status(),
                r2.language(), r2.jurisdiction(), r2.collectionMethod(), r2.consentTimestamp(), r2.issuedAt(),
                r2.expiresAt(), r2.revokedAt(), r2.piiPrincipal(), r2.piiControllers(), r2.services(),
                r2.safeguard(), r2.sensitivePiiCategoriesIncluded(), r2.privacyNoticeUri(),
                new ConsentReceipt.JwsMetadata("ES256", r2.jws().kid(), r2.jws().typ(),
                        r2.jws().canonicalization(), r2.jws().payloadDigestSha256(),
                        r2.jws().protectedHeader(), null, r2.jws().jwksUri(), r2.jws().signedAt()));
        assertThat(svc.verify(nullSig)).isFalse();

        String badHeader = Base64.getUrlEncoder().withoutPadding().encodeToString(
                "{\"alg\":\"ES256\",\"kid\":\"other-kid\",\"typ\":\"consent-receipt+jws\"}"
                        .getBytes(StandardCharsets.UTF_8));
        ConsentReceipt headerMismatch = new ConsentReceipt(
                r2.schemaVersion(), r2.receiptId(), r2.grantId(), r2.tenantId(), r2.version(), r2.status(),
                r2.language(), r2.jurisdiction(), r2.collectionMethod(), r2.consentTimestamp(), r2.issuedAt(),
                r2.expiresAt(), r2.revokedAt(), r2.piiPrincipal(), r2.piiControllers(), r2.services(),
                r2.safeguard(), r2.sensitivePiiCategoriesIncluded(), r2.privacyNoticeUri(),
                new ConsentReceipt.JwsMetadata("ES256", r2.jws().kid(), r2.jws().typ(),
                        r2.jws().canonicalization(), r2.jws().payloadDigestSha256(),
                        badHeader, r2.jws().signature(), r2.jws().jwksUri(), r2.jws().signedAt()));
        assertThat(svc.verify(headerMismatch)).isFalse();
    }

    @Test
    void kmsHttpAdapterSignsP1363AndDerRotatesJwksAndFailsClosed() throws Exception {
        KeyPair kp1 = generateEc();
        KeyPair kp2 = generateEc();
        AtomicReference<KeyPair> activeKp = new AtomicReference<>(kp1);
        AtomicReference<String> activeKid = new AtomicReference<>("kms-v1");
        AtomicBoolean returnDer = new AtomicBoolean(false);
        AtomicBoolean returnBadSig = new AtomicBoolean(false);
        AtomicBoolean failKms = new AtomicBoolean(false);
        AtomicBoolean emptyJwks = new AtomicBoolean(false);
        AtomicReference<String> lastAuth = new AtomicReference<>();
        AtomicReference<String> lastAlg = new AtomicReference<>();
        ObjectMapper om = new ObjectMapper();

        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/v1/keys/", ex -> {
            lastAuth.set(ex.getRequestHeaders().getFirst("Authorization"));
            String path = ex.getRequestURI().getPath();
            if (failKms.get()) {
                byte[] err = "{\"error\":\"hsm_offline\"}".getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(503, err.length);
                try (var os = ex.getResponseBody()) {
                    os.write(err);
                }
                return;
            }
            if ("GET".equalsIgnoreCase(ex.getRequestMethod()) && path.endsWith("/jwks")) {
                ECKey k1 = toJwk("kms-v1", kp1);
                ECKey k2 = toJwk("kms-v2", kp2);
                String jwks = emptyJwks.get()
                        ? "{\"keys\":[]}"
                        : ("kms-v2".equals(activeKid.get()) ? new JWKSet(List.of(k1, k2))
                                : new JWKSet(k1)).toString();
                byte[] out = jwks.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, out.length);
                try (var os = ex.getResponseBody()) {
                    os.write(out);
                }
                return;
            }
            if ("POST".equalsIgnoreCase(ex.getRequestMethod()) && path.endsWith("/sign")) {
                Map<?, ?> req = om.readValue(ex.getRequestBody().readAllBytes(), Map.class);
                lastAlg.set(String.valueOf(req.get("algorithm")));
                byte[] input = Base64.getUrlDecoder().decode(String.valueOf(req.get("signingInput")));
                try {
                    String b64;
                    if (returnBadSig.get()) {
                        b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[] {1, 2, 3});
                    } else {
                        String sigAlg = returnDer.get() ? "SHA256withECDSA" : "SHA256withECDSAinP1363Format";
                        Signature s = Signature.getInstance(sigAlg);
                        s.initSign(activeKp.get().getPrivate());
                        s.update(input);
                        b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(s.sign());
                    }
                    byte[] body = om.writeValueAsString(Map.of(
                            "keyId", activeKid.get(),
                            "algorithm", "ES256",
                            "signature", b64)).getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().add("Content-Type", "application/json");
                    ex.sendResponseHeaders(200, body.length);
                    try (var os = ex.getResponseBody()) {
                        os.write(body);
                    }
                    return;
                } catch (Exception ex2) {
                    throw new IllegalStateException(ex2);
                }
            }
            ex.sendResponseHeaders(404, -1);
        });
        srv.start();
        try {
            String base = "http://127.0.0.1:" + srv.getAddress().getPort();
            AtomicReference<Instant> clkNow = new AtomicReference<>(FIXED_NOW);
            Clock mutableClk = new Clock() {
                @Override
                public ZoneId getZone() {
                    return ZoneOffset.UTC;
                }

                @Override
                public Clock withZone(ZoneId z) {
                    return this;
                }

                @Override
                public Instant instant() {
                    return clkNow.get();
                }
            };
            KmsHsmReceiptSignerAdapter adapter = new KmsHsmReceiptSignerAdapter(
                    base, "kms-v1", "kms-secret-tok", 2000L, om, mutableClk);
            ReceiptSigningService svc = new ReceiptSigningService(adapter, base + "/v1/keys/kms-v1/jwks");

            ConsentReceipt r1 = svc.sign(sampleUnsigned("ten-kms"), FIXED_NOW);
            assertThat(lastAuth.get()).isEqualTo("Bearer kms-secret-tok");
            assertThat(lastAlg.get()).isEqualTo("ES256");
            assertThat(svc.verify(r1)).isTrue();
            assertThat(adapter.activePublicKey()).isEqualTo(kp1.getPublic());

            returnDer.set(true);
            activeKp.set(kp2);
            activeKid.set("kms-v2");
            ConsentReceipt r2 = svc.sign(sampleUnsigned("ten-kms"), FIXED_NOW.plusSeconds(5));
            assertThat(r2.jws().kid()).isEqualTo("kms-v2");
            clkNow.set(FIXED_NOW.plusSeconds(5));
            assertThat(svc.verify(r2)).isFalse();
            clkNow.set(FIXED_NOW.plusSeconds(11));
            assertThat(svc.verify(r2)).isTrue();
            assertThat(svc.verify(r1)).isTrue();
            assertThat(adapter.activePublicKey()).isEqualTo(kp2.getPublic());
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> exported = (List<Map<String, Object>>) adapter.exportJwks().get("keys");
            assertThat(exported).extracting(m -> m.get("kid")).contains("kms-v1", "kms-v2");

            returnBadSig.set(true);
            assertThatThrownBy(() -> svc.sign(sampleUnsigned("ten-kms"), FIXED_NOW.plusSeconds(15)))
                    .isInstanceOf(IllegalStateException.class);
            returnBadSig.set(false);

            emptyJwks.set(true);
            clkNow.set(FIXED_NOW.plusSeconds(400));
            assertThatThrownBy(adapter::exportJwks).isInstanceOf(IllegalStateException.class);
            emptyJwks.set(false);

            failKms.set(true);
            clkNow.set(FIXED_NOW.plusSeconds(800));
            assertThatThrownBy(() -> svc.sign(sampleUnsigned("ten-kms"), FIXED_NOW.plusSeconds(800)))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> svc.verify(r2)).isInstanceOf(IllegalStateException.class);
        } finally {
            srv.stop(0);
        }
    }

    @Test
    void receiptJwksWellKnownEndpointIsPublicAndValidRfc7517() throws Exception {
        mockMvc.perform(get("/.well-known/receipt-jwks.json").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("max-age=300")))
                .andExpect(jsonPath("$.keys[0].kty").value("EC"))
                .andExpect(jsonPath("$.keys[0].crv").value("P-256"))
                .andExpect(jsonPath("$.keys[0].alg").value("ES256"))
                .andExpect(jsonPath("$.keys[0].use").value("sig"))
                .andExpect(jsonPath("$.keys[0].kid").isNotEmpty())
                .andExpect(jsonPath("$.keys[0].x").isNotEmpty())
                .andExpect(jsonPath("$.keys[0].y").isNotEmpty());
    }

    private static ConsentReceipt.UnsignedReceipt sampleUnsigned(String tenantId) {
        return new ConsentReceipt.UnsignedReceipt(
                ConsentReceipt.SCHEMA_VERSION,
                UUID.randomUUID(),
                UUID.randomUUID(),
                tenantId,
                1,
                ReceiptStatus.ACTIVE,
                "en",
                "TR",
                "MOBILE_APP",
                FIXED_NOW,
                FIXED_NOW,
                FIXED_NOW.plusSeconds(3600),
                null,
                new ConsentReceipt.PiiPrincipal("drv-1", "APP", "LOCAL"),
                List.of(new ConsentReceipt.PiiController(
                        "emsp-1", "EV PnC", "CONTROLLER", "TR", "mailto:privacy@evpnc.local")),
                List.of(new ConsentReceipt.ServiceEntry("svc-pnc", "Plug & Charge", List.of(
                        new ConsentReceipt.PurposeSpecification(
                                "CHARGING-AUTHORISATION", "Charging", "Authorize", "CONTRACT", "EXPLICIT",
                                "v1", "hash-1", Set.of("EMAID"), List.of("TR"), "https://withdraw")))),
                null,
                false,
                "https://notice");
    }

    private static KeyPair generateEc() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return g.generateKeyPair();
    }

    private static ECKey toJwk(String kid, KeyPair kp) {
        return new ECKey.Builder(Curve.P_256, (ECPublicKey) kp.getPublic())
                .keyID(kid)
                .algorithm(JWSAlgorithm.ES256)
                .keyUse(KeyUse.SIGNATURE)
                .build();
    }
}
