package com.evpnc.consent.registry.catalogue;

import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link ConsentPurposeEntity}.
 */
public interface SpringDataConsentPurposeRepository extends ListCrudRepository<ConsentPurposeEntity, String> {
}
