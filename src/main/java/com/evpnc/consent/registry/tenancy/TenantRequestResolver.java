package com.evpnc.consent.registry.tenancy;

import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

/**
 * Extracts and validates tenant scope and caller principal metadata from HTTP request headers.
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
        String rawTenantId = headers.getFirst(HEADER_TENANT_ID);
        TenantId tenantId = tenantScopeService.resolveAndValidateTenant(rawTenantId);

        String rawPrincipalId = headers.getFirst(HEADER_PRINCIPAL_ID);
        String rawPrincipalTenantId = headers.getFirst(HEADER_PRINCIPAL_TENANT_ID);
        String rawPrincipalRole = headers.getFirst(HEADER_PRINCIPAL_ROLE);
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
        return TenantId.of(headers.getFirst(HEADER_TENANT_ID));
    }
}
