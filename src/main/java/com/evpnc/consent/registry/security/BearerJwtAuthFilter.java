package com.evpnc.consent.registry.security;

import com.evpnc.consent.registry.shared.ApiProblemResponse;
import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
// Spring Boot 4.1.2 ships Jackson 3 under tools.jackson.databind (verified by ./gradlew check)
import tools.jackson.databind.ObjectMapper;

/**
 * Enforces RS256 Bearer JWT authentication and tenant claim alignment on {@code /v1/**} and {@code /api/v1/**}.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class BearerJwtAuthFilter extends OncePerRequestFilter {

    public static final String ATTR_VERIFIED_CLAIMS = BearerJwtAuthFilter.class.getName() + ".VERIFIED_CLAIMS";
    private static final long JWKS_TTL_SECONDS = 300L;
    private static final long JWKS_REFRESH_COOLDOWN_SECONDS = 10L;

    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final boolean enabled;
    private final String jwksUri;
    private final String issuerUri;
    private final String audience;
    private final long clockSkewSeconds;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private volatile CachedJwks cachedJwks;

    public BearerJwtAuthFilter(
            ObjectMapper objectMapper, Clock clock,
            @Value("${registry.auth.enabled:false}") boolean enabled,
            @Value("${registry.auth.jwks-uri:}") String jwksUri,
            @Value("${registry.auth.issuer-uri:}") String issuerUri,
            @Value("${registry.auth.audience:evpnc-consent-decision}") String audience,
            @Value("${registry.auth.clock-skew-seconds:60}") long clockSkewSeconds) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.enabled = enabled;
        this.jwksUri = jwksUri == null ? "" : jwksUri.trim();
        this.issuerUri = issuerUri == null ? "" : issuerUri.trim();
        this.audience = audience == null ? "" : audience.trim();
        this.clockSkewSeconds = Math.max(0L, clockSkewSeconds);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri == null || (!uri.startsWith("/v1/") && !uri.startsWith("/api/v1/"));
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (!enabled) {
            chain.doFilter(req, res);
            return;
        }
        String auth = req.getHeader(HttpHeaders.AUTHORIZATION);
        String token = (auth != null && auth.startsWith("Bearer ")) ? auth.substring(7).trim() : "";
        if (token.isEmpty()) {
            reject(req, res, HttpStatus.UNAUTHORIZED, "MISSING_BEARER_TOKEN", "Bearer token required");
            return;
        }
        JWTClaimsSet claims = parseAndVerify(token);
        if (claims == null) {
            reject(req, res, HttpStatus.UNAUTHORIZED, "INVALID_TOKEN", "Invalid or unverifiable JWT");
            return;
        }
        Instant now = clock.instant();
        Date exp = claims.getExpirationTime();
        Date nbf = claims.getNotBeforeTime();
        if (exp == null || exp.toInstant().plusSeconds(clockSkewSeconds).isBefore(now)) {
            reject(req, res, HttpStatus.UNAUTHORIZED, "TOKEN_EXPIRED", "Bearer JWT has expired");
            return;
        }
        if (nbf != null && nbf.toInstant().minusSeconds(clockSkewSeconds).isAfter(now)) {
            reject(req, res, HttpStatus.UNAUTHORIZED, "TOKEN_NOT_YET_VALID", "Bearer JWT not active");
            return;
        }
        if (issuerUri.isBlank() || !issuerUri.equals(claims.getIssuer())) {
            reject(req, res, HttpStatus.UNAUTHORIZED, "INVALID_ISSUER", "Bearer JWT issuer mismatch");
            return;
        }
        if (audience.isBlank() || claims.getAudience() == null || !claims.getAudience().contains(audience)) {
            reject(req, res, HttpStatus.UNAUTHORIZED, "INVALID_AUDIENCE", "Bearer JWT audience mismatch");
            return;
        }
        String headerTenant = req.getHeader(TenantRequestResolver.HEADER_TENANT_ID);
        Object claimTenant = claims.getClaim("tenant_id");
        String claimTenantValue = claimTenant == null ? "" : String.valueOf(claimTenant).trim();
        if (claimTenantValue.isBlank()) {
            reject(req, res, HttpStatus.FORBIDDEN, "TENANT_MISMATCH",
                    "Authenticated token missing required tenant_id claim");
            return;
        }
        if (headerTenant != null && !headerTenant.isBlank()
                && !claimTenantValue.equalsIgnoreCase(headerTenant.trim())) {
            reject(req, res, HttpStatus.FORBIDDEN, "TENANT_MISMATCH",
                    "Token tenant_id does not match X-Tenant-Id header");
            return;
        }
        req.setAttribute(ATTR_VERIFIED_CLAIMS, claims);
        chain.doFilter(req, res);
    }

    private JWTClaimsSet parseAndVerify(String token) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm())) {
                return null;
            }
            String kid = jwt.getHeader().getKeyID();
            JWKSet jwks = fetchJwks(kid, false);
            if (jwks == null) {
                return null;
            }
            if (!verifyWithSet(jwt, jwks, kid)) {
                if (kid == null || hasKeyId(jwks, kid)) {
                    return null;
                }
                jwks = fetchJwks(kid, true);
                if (jwks == null || !verifyWithSet(jwt, jwks, kid)) {
                    return null;
                }
            }
            return jwt.getJWTClaimsSet();
        } catch (ParseException | JOSEException ex) {
            return null;
        }
    }

    private static boolean verifyWithSet(SignedJWT jwt, JWKSet set, String kid) throws JOSEException {
        for (JWK key : set.getKeys()) {
            if (key instanceof RSAKey rsa && (kid == null || kid.equals(rsa.getKeyID()))
                    && jwt.verify(new RSASSAVerifier(rsa))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasKeyId(JWKSet set, String kid) {
        return set.getKeys().stream().anyMatch(k -> kid.equals(k.getKeyID()));
    }

    private JWKSet fetchJwks(String kid, boolean forceRefresh) {
        if (jwksUri.isBlank()) {
            return null;
        }
        Instant now = clock.instant();
        CachedJwks current = this.cachedJwks;
        if (current != null && current.expiresAt().isAfter(now)) {
            if (!forceRefresh || (kid != null && hasKeyId(current.jwkSet(), kid))
                    || current.fetchedAt().plusSeconds(JWKS_REFRESH_COOLDOWN_SECONDS).isAfter(now)) {
                return current.jwkSet();
            }
        }
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(jwksUri)).timeout(Duration.ofSeconds(3)).GET().build();
            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                return null;
            }
            JWKSet loaded = JWKSet.parse(res.body());
            this.cachedJwks = new CachedJwks(loaded, now, now.plusSeconds(JWKS_TTL_SECONDS));
            return loaded;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException | ParseException | IllegalArgumentException ex) {
            return null;
        }
    }

    private void reject(
            HttpServletRequest req, HttpServletResponse res, HttpStatus status, String code, String detail)
            throws IOException {
        if (status == HttpStatus.UNAUTHORIZED) {
            res.setHeader(HttpHeaders.WWW_AUTHENTICATE,
                    "Bearer realm=\"evpnc-consent\", error=\"invalid_token\"");
        }
        String slug = code.toLowerCase(Locale.ROOT).replace('_', '-');
        ApiProblemResponse body = new ApiProblemResponse(
                "https://errors.evpnc.example/" + slug, status.getReasonPhrase(), status.value(),
                code, detail, req.getRequestURI(), null, clock.instant(), List.of());
        res.setStatus(status.value());
        res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        res.getWriter().write(objectMapper.writeValueAsString(body));
    }

    private record CachedJwks(JWKSet jwkSet, Instant fetchedAt, Instant expiresAt) {
    }
}
