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
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.RequestPath;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

/**
 * Enforces RS256 Bearer JWT authentication, OAuth2 scope enforcement on dashboard routes,
 * and tenant claim alignment on {@code /v1/**} and {@code /api/v1/**}.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class BearerJwtAuthFilter extends OncePerRequestFilter {

    public static final String ATTR_VERIFIED_CLAIMS = BearerJwtAuthFilter.class.getName() + ".VERIFIED_CLAIMS";
    private static final long JWKS_TTL_SECONDS = 300L;
    private static final long JWKS_REFRESH_COOLDOWN_SECONDS = 10L;
    private static final Set<String> CONSENT_SOURCE_ROLES = Set.of(
            "DRIVER", "DPO", "ADMIN", "EMSP_SERVICE", "EDEVLET_BRIDGE", "SERVICE");
    private static final Set<String> PUBLIC_ALLOWLIST = Set.of(
            "/",
            "/index.html",
            "/app.js",
            "/client.js",
            "/dashboard.css",
            "/tokens.css",
            "/favicon.svg",
            "/actuator/health",
            "/.well-known/receipt-jwks.json");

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
        if (request == null || hasEncodedOrMatrixPath(request)) {
            return false;
        }
        String path = canonicalPath(request);
        return PUBLIC_ALLOWLIST.contains(path) || path.startsWith("/actuator/health/");
    }

    /**
     * Resolves canonical servlet path matching Spring WebMVC's RequestPath normalization
     * (strips semicolon matrix parameters, percent-decodes segments, collapses empty slashes).
     */
    public static String canonicalPath(HttpServletRequest request) {
        if (request == null) {
            return "";
        }
        String rawUri = request.getRequestURI();
        if (rawUri == null || rawUri.isBlank()) {
            String servletPath = request.getServletPath();
            return servletPath == null ? "" : servletPath;
        }
        try {
            String contextPath = request.getContextPath();
            PathContainer pathWithinApp = RequestPath.parse(rawUri, contextPath).pathWithinApplication();
            StringBuilder normalized = new StringBuilder();
            for (PathContainer.Element element : pathWithinApp.elements()) {
                if (element instanceof PathContainer.PathSegment segment) {
                    String value = segment.valueToMatch();
                    if (!value.isEmpty()) {
                        normalized.append('/').append(value);
                    }
                }
            }
            return normalized.isEmpty() ? "/" : normalized.toString();
        } catch (IllegalArgumentException ex) {
            return rawUri;
        }
    }

    private static boolean hasEncodedOrMatrixPath(HttpServletRequest request) {
        String rawUri = request.getRequestURI();
        return rawUri != null && (rawUri.indexOf(';') >= 0 || rawUri.indexOf('%') >= 0 || rawUri.contains(".."));
    }

    private static boolean hasPathTraversal(HttpServletRequest request) {
        String rawUri = request == null ? null : request.getRequestURI();
        if (rawUri != null && rawUri.contains("..")) {
            return true;
        }
        String canonical = canonicalPath(request);
        return canonical.contains("/..") || canonical.equals("..");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (!enabled) {
            chain.doFilter(req, res);
            return;
        }
        if (hasPathTraversal(req)) {
            reject(req, res, HttpStatus.BAD_REQUEST, "INVALID_REQUEST_PATH",
                    "Path traversal segments are not permitted");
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
        if (!hasRequiredScope(req, claims)) {
            reject(req, res, HttpStatus.FORBIDDEN, "INSUFFICIENT_SCOPE",
                    "Token lacks required OAuth2 scope for endpoint");
            return;
        }
        if (isConsentSourceRoute(canonicalPath(req)) && !hasConsentSourceRole(claims)) {
            reject(req, res, HttpStatus.FORBIDDEN, "INSUFFICIENT_ROLE",
                    "Token lacks authorized RBAC role for ConsentSource endpoint");
            return;
        }
        req.setAttribute(ATTR_VERIFIED_CLAIMS, claims);
        chain.doFilter(req, res);
    }

    private static boolean hasRequiredScope(HttpServletRequest req, JWTClaimsSet claims) {
        String uri = canonicalPath(req);
        if (uri.isEmpty()) {
            return false;
        }
        Set<String> scopes = extractScopes(claims);
        if (scopes.isEmpty()) {
            return false;
        }
        String method = req.getMethod() == null ? "GET" : req.getMethod().toUpperCase(Locale.ROOT);
        boolean writeOp = "POST".equals(method) || "PUT".equals(method)
                || "PATCH".equals(method) || "DELETE".equals(method);
        if (isDecisionRoute(uri)) {
            if (writeOp && scopes.contains("consent:decisions:evaluate")) {
                return true;
            }
        }
        if (isConsentSourceRoute(uri)) {
            if (writeOp) {
                return scopes.contains("consent:sources:write")
                        || scopes.contains("ev:consent:write")
                        || scopes.contains("consent:grants:write");
            }
            return scopes.contains("consent:sources:read")
                    || scopes.contains("consent:sources:write")
                    || scopes.contains("ev:consent:read")
                    || scopes.contains("ev:consent:write");
        }
        if (writeOp) {
            return scopes.contains("ev:consent:write")
                    || scopes.contains("consent:grants:write")
                    || scopes.contains("consent:projections:write");
        }
        return scopes.contains("ev:consent:read")
                || scopes.contains("ev:consent:write")
                || scopes.contains("consent:receipts:read")
                || scopes.contains("consent:grants:write")
                || scopes.contains("consent:projections:write");
    }

    private static boolean isDecisionRoute(String uri) {
        return uri.startsWith("/api/v1/decisions/") || uri.startsWith("/v1/decisions/");
    }

    private static boolean isConsentSourceRoute(String uri) {
        return "/api/v1/consent-sources".equals(uri) || uri.startsWith("/api/v1/consent-sources/")
                || "/v1/consent-sources".equals(uri) || uri.startsWith("/v1/consent-sources/");
    }

    private static boolean hasConsentSourceRole(JWTClaimsSet claims) {
        for (String role : extractRoles(claims)) {
            if (CONSENT_SOURCE_ROLES.contains(role)) {
                return true;
            }
        }
        return false;
    }

    public static Set<String> extractRoles(JWTClaimsSet claims) {
        Set<String> raw = new LinkedHashSet<>();
        addScopeObj(raw, claims.getClaim("principal_role"));
        addScopeObj(raw, claims.getClaim("role"));
        addScopeObj(raw, claims.getClaim("roles"));
        addScopeObj(raw, claims.getClaim("authorities"));
        Set<String> normalized = new LinkedHashSet<>();
        for (String r : raw) {
            normalized.add(r.toUpperCase(Locale.ROOT));
        }
        return Collections.unmodifiableSet(normalized);
    }

    public static String resolvePrimaryRoleClaim(JWTClaimsSet claims) {
        for (String r : extractRoles(claims)) {
            return r;
        }
        return null;
    }

    public static Set<String> extractScopes(JWTClaimsSet claims) {
        Set<String> scopes = new LinkedHashSet<>();
        addScopeObj(scopes, claims.getClaim("scope"));
        addScopeObj(scopes, claims.getClaim("scp"));
        return Set.copyOf(scopes);
    }

    private static void addScopeObj(Set<String> out, Object raw) {
        if (raw instanceof Collection<?> col) {
            for (Object item : col) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    out.add(String.valueOf(item).trim());
                }
            }
        } else if (raw != null) {
            for (String token : String.valueOf(raw).trim().split("\\s+")) {
                if (!token.isBlank()) {
                    out.add(token);
                }
            }
        }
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
        String rawCorr = req.getHeader(TenantRequestResolver.HEADER_CORRELATION_ID);
        String corrId = (rawCorr != null && !rawCorr.isBlank()) ? rawCorr.trim() : UUID.randomUUID().toString();
        String slug = code.toLowerCase(Locale.ROOT).replace('_', '-');
        ApiProblemResponse body = new ApiProblemResponse(
                "https://errors.evpnc.example/" + slug, status.getReasonPhrase(), status.value(),
                code, detail, req.getRequestURI(), corrId, clock.instant(), List.of());
        res.setStatus(status.value());
        res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        res.getWriter().write(objectMapper.writeValueAsString(body));
    }

    private record CachedJwks(JWKSet jwkSet, Instant fetchedAt, Instant expiresAt) {
    }
}
