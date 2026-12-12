package com.evpnc.consent.registry.safeguards;

import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link SafeguardEntity}.
 */
public interface SpringDataSafeguardRepository extends ListCrudRepository<SafeguardEntity, String> {
}
