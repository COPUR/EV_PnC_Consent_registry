package com.evpnc.consent.registry.receipts;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.impl.ECDSA;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Fail-closed HTTP KMS/HSM adapter calling {@code POST /v1/keys/{keyId}/sign} and
 * {@code GET /v1/keys/{keyId}/jwks} with Bearer authentication and short-lived JWKS caching.
 */
public class KmsHsmReceiptSignerAdapter implements ReceiptSignerPort {

    public static final String MODE = "kms-http";
    private static final long JWKS_TTL_SECONDS = 300L;
    private static final long JWKS_COOLDOWN_SECONDS = 10L;

    private final String baseUrl;
    private final String keyId;
    private final String authToken;
    private final Duration timeout;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final HttpClient http;
    private final AtomicReference<String> lastSigningKeyId;
    private volatile CachedJwks cachedJwks;

    public KmsHsmReceiptSignerAdapter(
            String baseUrl,
            String keyId,
            String authToken,
            long timeoutMs,
            ObjectMapper mapper,
            Clock clock) {
        this.baseUrl = validateHttpBaseUrl(baseUrl);
        this.keyId = requireNonBlank(keyId, "kmsKeyId");
        this.lastSigningKeyId = new AtomicReference<>(this.keyId);
        this.authToken = requireNonBlank(authToken, "kmsAuthToken");
        long clamped = Math.max(500L, Math.min(15_000L, timeoutMs));
        this.timeout = Duration.ofMillis(clamped);
        this.mapper = Objects.requireNonNull(mapper, "mapper must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.min(clamped, 3000L)))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public SignedPayload sign(byte[] signingInput) {
        if (signingInput == null || signingInput.length == 0) {
            throw new IllegalArgumentException("signingInput must not be empty");
        }
        String url = baseUrl + "/v1/keys/" + encodeSegment(keyId) + "/sign";
        Map<String, Object> reqBody = Map.of(
                "algorithm", "ES256",
                "signingInput", Base64.getUrlEncoder().withoutPadding().encodeToString(signingInput));
        try {
            String json = mapper.writeValueAsString(reqBody);
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + authToken)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300 || response.body() == null) {
                throw new IllegalStateException("KMS sign failed with status=" + response.statusCode());
            }
            Map<?, ?> parsed = mapper.readValue(response.body(), Map.class);
            if (parsed == null || parsed.get("signature") == null) {
                throw new IllegalStateException("KMS sign response missing signature");
            }
            String respKeyId = parsed.get("keyId") == null ? keyId : String.valueOf(parsed.get("keyId")).trim();
            if (respKeyId.isEmpty()) {
                respKeyId = keyId;
            }
            lastSigningKeyId.set(respKeyId);
            String p1363Sig = normalizeToP1363Base64Url(String.valueOf(parsed.get("signature")).trim());
            return new SignedPayload(respKeyId, p1363Sig);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("KMS sign request interrupted", ex);
        } catch (IOException | JacksonException ex) {
            throw new IllegalStateException("KMS sign call failed: " + ex.getMessage(), ex);
        }
    }

    @Override
    public Optional<PublicKey> resolvePublicKey(String kid) {
        if (kid == null || kid.isBlank()) {
            return Optional.empty();
        }
        String trimmed = kid.trim();
        CachedJwks current = fetchOrReuseJwks(trimmed);
        return Optional.ofNullable(current.publicKeys().get(trimmed));
    }

    @Override
    public PublicKey activePublicKey() {
        String active = lastSigningKeyId.get();
        return resolvePublicKey(active)
                .orElseThrow(() -> new IllegalStateException("KMS JWKS missing active keyId=" + active));
    }

    @Override
    public String activeKeyId() {
        return lastSigningKeyId.get();
    }

    @Override
    public Map<String, Object> exportJwks() {
        return fetchOrReuseJwks(lastSigningKeyId.get()).jwkSet().toJSONObject();
    }

    @Override
    public String adapterMode() {
        return MODE;
    }

    private CachedJwks fetchOrReuseJwks(String wantedKid) {
        Instant now = clock.instant();
        CachedJwks current = this.cachedJwks;
        if (current != null && current.expiresAt().isAfter(now)) {
            boolean hasKid = wantedKid == null || current.publicKeys().containsKey(wantedKid);
            if (hasKid || current.fetchedAt().plusSeconds(JWKS_COOLDOWN_SECONDS).isAfter(now)) {
                return current;
            }
        }
        synchronized (this) {
            now = clock.instant();
            current = this.cachedJwks;
            if (current != null && current.expiresAt().isAfter(now)) {
                boolean hasKid = wantedKid == null || current.publicKeys().containsKey(wantedKid);
                if (hasKid || current.fetchedAt().plusSeconds(JWKS_COOLDOWN_SECONDS).isAfter(now)) {
                    return current;
                }
            }
            CachedJwks loaded = loadJwksFromKms(now);
            this.cachedJwks = loaded;
            return loaded;
        }
    }

    private CachedJwks loadJwksFromKms(Instant now) {
        String url = baseUrl + "/v1/keys/" + encodeSegment(keyId) + "/jwks";
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + authToken)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200 || response.body() == null) {
                throw new IllegalStateException("KMS JWKS failed with status=" + response.statusCode());
            }
            JWKSet rawSet = JWKSet.parse(response.body());
            Map<String, PublicKey> keys = new LinkedHashMap<>();
            List<JWK> ecJwks = new ArrayList<>();
            for (JWK jwk : rawSet.getKeys()) {
                if (jwk instanceof ECKey ecKey && Curve.P_256.equals(ecKey.getCurve())) {
                    boolean validUse = ecKey.getKeyUse() == null || KeyUse.SIGNATURE.equals(ecKey.getKeyUse());
                    boolean validAlg = ecKey.getAlgorithm() == null
                            || JWSAlgorithm.ES256.equals(ecKey.getAlgorithm());
                    String kid = ecKey.getKeyID();
                    if (validUse && validAlg && kid != null && !kid.isBlank()) {
                        keys.put(kid.trim(), ecKey.toECPublicKey());
                        ecJwks.add(new ECKey.Builder(ecKey.toPublicJWK())
                                .algorithm(JWSAlgorithm.ES256)
                                .keyUse(KeyUse.SIGNATURE)
                                .build());
                    }
                }
            }
            if (keys.isEmpty()) {
                throw new IllegalStateException("KMS JWKS returned no valid EC P-256 verification keys");
            }
            return new CachedJwks(
                    Map.copyOf(keys),
                    new JWKSet(ecJwks),
                    now,
                    now.plusSeconds(JWKS_TTL_SECONDS));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("KMS JWKS request interrupted", ex);
        } catch (IOException | ParseException | JOSEException ex) {
            throw new IllegalStateException("KMS JWKS fetch failed: " + ex.getMessage(), ex);
        }
    }

    private static String normalizeToP1363Base64Url(String rawB64) {
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(rawB64);
            byte[] p1363 = decoded.length == 64 ? decoded : ECDSA.transcodeSignatureToConcat(decoded, 64);
            if (p1363.length != 64) {
                throw new IllegalStateException("Unexpected ES256 signature length=" + p1363.length);
            }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(p1363);
        } catch (IllegalArgumentException | JOSEException ex) {
            throw new IllegalStateException("Invalid ES256 signature returned by KMS", ex);
        }
    }

    private static String validateHttpBaseUrl(String raw) {
        String trimmed = requireNonBlank(raw, "kmsBaseUrl");
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("kmsBaseUrl must be a valid http(s) URI", ex);
        }
        String scheme = uri.getScheme();
        if ((!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                || uri.getHost() == null || uri.getHost().isBlank()
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalStateException("kmsBaseUrl must be a valid http(s) URI");
        }
        return trimmed;
    }

    private static String requireNonBlank(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException(field + " must not be blank");
        }
        return raw.trim();
    }

    private static String encodeSegment(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private record CachedJwks(Map<String, PublicKey> publicKeys, JWKSet jwkSet, Instant fetchedAt, Instant expiresAt) {
    }
}
