package com.evpnc.consent.registry.tenancy;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * Validates tenant scope isolation and caller principal binding (RC-TEN-001, RC-TEN-002).
 */
@Service
public class TenantScopeService {

    private final TenantRepository tenantRepository;
    private final TenantProperties properties;
    private final Clock clock;

    public TenantScopeService(
            TenantRepository tenantRepository,
            TenantProperties properties,
            Clock clock) {
        this.tenantRepository = Objects.requireNonNull(tenantRepository, "tenantRepository must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public TenantRecord registerTenant(TenantId tenantId, String displayName) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (displayName == null || displayName.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "TENANT_DISPLAY_NAME_MISSING",
                    "Tenant displayName must not be blank");
        }
        TenantRecord record = new TenantRecord(
                tenantId,
                displayName.trim(),
                TenantStatus.ACTIVE,
                clock.instant());
        return tenantRepository.save(record);
    }

    public TenantRecord suspendTenant(TenantId tenantId) {
        TenantRecord current = tenantRepository.findById(tenantId)
                .orElseGet(() -> new TenantRecord(
                        tenantId,
                        tenantId.value(),
                        TenantStatus.ACTIVE,
                        clock.instant()));
        return tenantRepository.save(current.suspend());
    }

    public TenantId resolveAndValidateTenant(String rawTenantId) {
        TenantId tenantId = TenantId.of(rawTenantId);
        Optional<TenantRecord> existing = tenantRepository.findById(tenantId);
        if (existing.isPresent() && !existing.get().isActive()) {
            throw new DomainException(
                    ErrorKind.FORBIDDEN,
                    "TENANT_SUSPENDED",
                    "Tenant is suspended: " + tenantId.value());
        }
        if (properties.isRequireRegistered() && existing.isEmpty()) {
            throw new DomainException(
                    ErrorKind.FORBIDDEN,
                    "TENANT_NOT_REGISTERED",
                    "Tenant is not registered: " + tenantId.value());
        }
        return tenantId;
    }

    public boolean isTenantActive(TenantId tenantId) {
        Optional<TenantRecord> existing = tenantRepository.findById(tenantId);
        if (existing.isPresent()) {
            return existing.get().isActive();
        }
        return !properties.isRequireRegistered();
    }

    public PrincipalContext validatePrincipal(
            TenantId scopeTenant,
            String rawPrincipalId,
            String rawPrincipalTenantId,
            String rawRole) {
        Objects.requireNonNull(scopeTenant, "scopeTenant must not be null");
        if (rawPrincipalTenantId != null) {
            if (rawPrincipalTenantId.isBlank()) {
                throw new DomainException(
                        ErrorKind.FORBIDDEN,
                        "TENANT_PRINCIPAL_MISMATCH",
                        "X-Principal-Tenant-Id must not be blank when supplied");
            }
            TenantId principalTenant = TenantId.of(rawPrincipalTenantId);
            if (!principalTenant.equals(scopeTenant)) {
                throw new DomainException(
                        ErrorKind.FORBIDDEN,
                        "TENANT_PRINCIPAL_MISMATCH",
                        "Principal tenant does not match X-Tenant-Id scope");
            }
        }
        if (rawPrincipalId != null && rawPrincipalId.isBlank()) {
            throw new DomainException(
                    ErrorKind.UNAUTHORIZED,
                    "PRINCIPAL_ID_MISSING",
                    "X-Principal-Id must not be blank when supplied");
        }
        String effectivePrincipalId = rawPrincipalId != null
                ? rawPrincipalId.trim()
                : "service:" + scopeTenant.value();
        PrincipalRole effectiveRole = PrincipalRole.parseOrDefault(rawRole, PrincipalRole.EMSP_SERVICE);
        return new PrincipalContext(scopeTenant, effectivePrincipalId, effectiveRole);
    }

    public void assertPrincipalMatchesScope(TenantId scopeTenant, PrincipalContext principal) {
        Objects.requireNonNull(scopeTenant, "scopeTenant must not be null");
        Objects.requireNonNull(principal, "principal must not be null");
        if (!scopeTenant.equals(principal.tenantId())) {
            throw new DomainException(
                    ErrorKind.FORBIDDEN,
                    "TENANT_PRINCIPAL_MISMATCH",
                    "Principal belongs to another tenant");
        }
    }

    public void assertPrincipalCanActForDriver(PrincipalContext principal, String driverRef) {
        Objects.requireNonNull(principal, "principal must not be null");
        if (driverRef == null || driverRef.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "DRIVER_REF_MISSING",
                    "driverRef must not be blank");
        }
        if (principal.role() == PrincipalRole.DRIVER
                && !principal.principalId().equals(driverRef.trim())) {
            throw new DomainException(
                    ErrorKind.FORBIDDEN,
                    "PRINCIPAL_DRIVER_MISMATCH",
                    "Driver principal may only act on its own driverRef");
        }
    }
}
