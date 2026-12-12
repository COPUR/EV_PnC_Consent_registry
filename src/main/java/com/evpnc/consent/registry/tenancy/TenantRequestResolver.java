package com.evpnc.consent.registry.tenancy;

import com.evpnc.consent.registry.security.BearerJwtAuthFilter;
import com.nimbusds.jwt.JWTClaimsSet;
import jakarta.servlet.http.HttpServletRequest;
import java.text.ParseException;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Extracts and validates tenant scope and caller principal metadata, binding verified
 * Bearer JWT claims when present so self-asserted role headers cannot escalate privilege.
 */
@Component
public class TenantRequestResolver {

    public static final String HEADER_TENANT_ID = "X-Tenant-Id";
    public static final String HEADER_PRINCIPAL_ID = "X-Principal-Id";
    public static final String HEADER_PRINCIPAL_TENANT_ID = "X-Principal-Tenant-Id";
    public static final String HEADER_PRINCIPAL_ROLE = "X-Principal-Role";
    public static final String HEADER_CORRELATION_ID = "X-Correlation-Id";

    private final TenantScopeService tenantScopeService;

    public TenantRequestResolver(TenantScopeService tenantScopeService) {
        this.tenantScopeService = Objects.requireNonNull(
                tenantScopeService,
                "tenantScopeService must not be null");
    }

    public TenantRequestScope resolve(HttpHeaders headers) {
        JWTClaimsSet verifiedClaims = verifiedJwtClaims();
        String rawTenantId = headers.getFirst(HEADER_TENANT_ID);
        if ((rawTenantId == null || rawTenantId.isBlank()) && verifiedClaims != null) {
            rawTenantId = stringClaim(verifiedClaims, "tenant_id");
        }
        TenantId tenantId = tenantScopeService.resolveAndValidateTenant(rawTenantId);

        String rawPrincipalId = headers.getFirst(HEADER_PRINCIPAL_ID);
        String rawPrincipalTenantId = headers.getFirst(HEADER_PRINCIPAL_TENANT_ID);
        String rawPrincipalRole = headers.getFirst(HEADER_PRINCIPAL_ROLE);

        if (verifiedClaims != null) {
            String jwtSub = verifiedClaims.getSubject();
            if (jwtSub != null && !jwtSub.isBlank()) {
                rawPrincipalId = jwtSub.trim();
            }
            String jwtTenant = stringClaim(verifiedClaims, "tenant_id");
            if (jwtTenant != null && !jwtTenant.isBlank()) {
                rawPrincipalTenantId = jwtTenant.trim();
            }
            String jwtRole = firstNonBlankClaim(verifiedClaims, "principal_role", "role");
            if (jwtRole != null) {
                rawPrincipalRole = jwtRole;
            }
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
        JWTClaimsSet verifiedClaims = verifiedJwtClaims();
        String rawTenant = headers.getFirst(HEADER_TENANT_ID);
        if ((rawTenant == null || rawTenant.isBlank()) && verifiedClaims != null) {
            rawTenant = stringClaim(verifiedClaims, "tenant_id");
        }
        return TenantId.of(rawTenant);
    }

    private static JWTClaimsSet verifiedJwtClaims() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs instanceof ServletRequestAttributes servletAttrs) {
            HttpServletRequest req = servletAttrs.getRequest();
            Object attr = req.getAttribute(BearerJwtAuthFilter.ATTR_VERIFIED_CLAIMS);
            if (attr instanceof JWTClaimsSet claims) {
                return claims;
            }
        }
        return null;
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
