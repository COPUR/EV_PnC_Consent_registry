package com.evpnc.consent.registry.tenancy;

import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link TenantEntity} records in {@code registry_global}.
 */
public interface SpringDataTenantRepository extends ListCrudRepository<TenantEntity, String> {
}
