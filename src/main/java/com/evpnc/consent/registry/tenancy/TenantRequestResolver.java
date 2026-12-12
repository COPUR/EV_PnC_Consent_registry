package com.evpnc.consent.registry.tenancy;

import com.evpnc.consent.registry.security.BearerJwtAuthFilter;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.nimbusds.jwt.JWTClaimsSet;
import jakarta.servlet.http.HttpServletRequest;
import java.text.ParseException;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Extracts and validates tenant scope and caller principal metadata, strictly deriving
 * identity and role from verified Bearer JWT claims whenever authenticated.
 */
@Component
public class TenantRequestResolver {

    public static final String HEADER_TENANT_ID = "X-Tenant-Id";
    public static final String HEADER_PRINCIPAL_ID = "X-Principal-Id";
    public static final String HEADER_PRINCIPAL_TENANT_ID = "X-Principal-Tenant-Id";
    public static final String HEADER_PRINCIPAL_ROLE = "X-Principal-Role";
    public static final String HEADER_CORRELATION_ID = "X-Correlation-Id";
    private static final Set<String> LOCAL_OIDC_OPERATOR_SCOPES = Set.of(
            "consent:decisions:evaluate",
            "consent:grants:write",
            "consent:receipts:read",
            "consent:projections:write");

    private final TenantScopeService tenantScopeService;
    private final boolean authEnabled;

    public TenantRequestResolver(TenantScopeService tenantScopeService) {
        this(tenantScopeService, false);
    }

    @Autowired
    public TenantRequestResolver(
            TenantScopeService tenantScopeService,
            @Value("${registry.auth.enabled:false}") boolean authEnabled) {
        this.tenantScopeService = Objects.requireNonNull(
                tenantScopeService,
                "tenantScopeService must not be null");
        this.authEnabled = authEnabled;
    }

    public TenantRequestScope resolve(HttpHeaders headers) {
        HttpServletRequest servletRequest = currentRequest();
        JWTClaimsSet verifiedClaims = verifiedJwtClaims(servletRequest);

        String rawTenantId = headers.getFirst(HEADER_TENANT_ID);
        if ((rawTenantId == null || rawTenantId.isBlank()) && verifiedClaims != null) {
            rawTenantId = stringClaim(verifiedClaims, "tenant_id");
        }
        TenantId tenantId = tenantScopeService.resolveAndValidateTenant(rawTenantId);

        String rawPrincipalId;
        String rawPrincipalTenantId;
        String rawPrincipalRole;

        if (verifiedClaims != null) {
            String jwtSub = verifiedClaims.getSubject();
            if (jwtSub == null || jwtSub.isBlank()) {
                throw new DomainException(
                        ErrorKind.UNAUTHORIZED,
                        "PRINCIPAL_ID_MISSING",
                        "Verified Bearer JWT subject (sub) claim is required");
            }
            rawPrincipalId = jwtSub.trim();
            String jwtTenant = stringClaim(verifiedClaims, "tenant_id");
            if (jwtTenant == null || jwtTenant.isBlank()) {
                throw new DomainException(
                        ErrorKind.FORBIDDEN,
                        "TENANT_MISMATCH",
                        "Verified Bearer JWT tenant_id claim is required");
            }
            rawPrincipalTenantId = jwtTenant.trim();
            String jwtRole = firstNonBlankClaim(verifiedClaims, "principal_role", "role");
            if (jwtRole != null) {
                rawPrincipalRole = jwtRole;
            } else if (allowsInternalOperatorHeaderDelegation(servletRequest, verifiedClaims)) {
                String hdrRole = headers.getFirst(HEADER_PRINCIPAL_ROLE);
                rawPrincipalRole = (hdrRole != null && !hdrRole.isBlank())
                        ? hdrRole.trim()
                        : PrincipalRole.EMSP_SERVICE.name();
            } else if (hasFullLocalOperatorScopes(verifiedClaims)) {
                rawPrincipalRole = PrincipalRole.EMSP_SERVICE.name();
            } else {
                rawPrincipalRole = PrincipalRole.DRIVER.name();
            }
        } else {
            if (authEnabled) {
                throw new DomainException(
                        ErrorKind.UNAUTHORIZED,
                        "MISSING_BEARER_TOKEN",
                        "Verified Bearer JWT required when authentication is enabled");
            }
            rawPrincipalId = headers.getFirst(HEADER_PRINCIPAL_ID);
            rawPrincipalTenantId = headers.getFirst(HEADER_PRINCIPAL_TENANT_ID);
            rawPrincipalRole = headers.getFirst(HEADER_PRINCIPAL_ROLE);
        }

        PrincipalContext principal = tenantScopeService.validatePrincipal(
                tenantId,
                rawPrincipalId,
                rawPrincipalTenantId,
                rawPrincipalRole);

        String rawCorrelationId = headers.getFirst(HEADER_CORRELATION_ID);
        String correlationId = (rawCorrelationId != null && !rawCorrelationId.isBlank())
                ? rawCorrelationId.trim()
                : UUID.randomUUID().toString();

        return new TenantRequestScope(tenantId, principal, correlationId);
    }

    public TenantId resolveTenantOnlyAllowingSuspended(HttpHeaders headers) {
        JWTClaimsSet verifiedClaims = verifiedJwtClaims(currentRequest());
        if (verifiedClaims == null && authEnabled) {
            throw new DomainException(
                    ErrorKind.UNAUTHORIZED,
                    "MISSING_BEARER_TOKEN",
                    "Verified Bearer JWT required when authentication is enabled");
        }
        String rawTenant = headers.getFirst(HEADER_TENANT_ID);
        if ((rawTenant == null || rawTenant.isBlank()) && verifiedClaims != null) {
            rawTenant = stringClaim(verifiedClaims, "tenant_id");
        }
        return TenantId.of(rawTenant);
    }

    private static boolean allowsInternalOperatorHeaderDelegation(
            HttpServletRequest req, JWTClaimsSet verifiedClaims) {
        String uri = BearerJwtAuthFilter.canonicalPath(req);
        if (uri.isEmpty()
                || uri.startsWith("/api/v1/dashboard") || uri.startsWith("/v1/dashboard")
                || uri.startsWith("/api/v1/metrics") || uri.startsWith("/v1/metrics")
                || uri.startsWith("/api/v1/telemetry/") || uri.startsWith("/v1/telemetry/")
                || uri.startsWith("/api/v1/driver/") || uri.startsWith("/v1/driver/")
                || uri.startsWith("/api/v1/propagation") || uri.startsWith("/v1/propagation")) {
            return false;
        }
        Set<String> scopes = BearerJwtAuthFilter.extractScopes(verifiedClaims);
        return scopes.contains("consent:projections:write");
    }

    private static boolean hasFullLocalOperatorScopes(JWTClaimsSet verifiedClaims) {
        return BearerJwtAuthFilter.extractScopes(verifiedClaims).containsAll(LOCAL_OIDC_OPERATOR_SCOPES);
    }

    private static HttpServletRequest currentRequest() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        return (attrs instanceof ServletRequestAttributes servletAttrs) ? servletAttrs.getRequest() : null;
    }

    private static JWTClaimsSet verifiedJwtClaims(HttpServletRequest req) {
        if (req == null) {
            return null;
        }
        Object attr = req.getAttribute(BearerJwtAuthFilter.ATTR_VERIFIED_CLAIMS);
        return (attr instanceof JWTClaimsSet claims) ? claims : null;
    }

    private static String firstNonBlankClaim(JWTClaimsSet claims, String primary, String fallback) {
        String p = stringClaim(claims, primary);
        if (p != null && !p.isBlank()) {
            return p.trim();
        }
        String f = stringClaim(claims, fallback);
        return (f != null && !f.isBlank()) ? f.trim() : null;
    }

    private static String stringClaim(JWTClaimsSet claims, String name) {
        try {
            return claims.getStringClaim(name);
        } catch (ParseException ex) {
            Object raw = claims.getClaim(name);
            return raw == null ? null : String.valueOf(raw);
        }
    }
}
