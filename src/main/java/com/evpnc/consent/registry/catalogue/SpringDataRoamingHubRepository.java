package com.evpnc.consent.registry.catalogue;

import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link RoamingHubEntity}.
 */
public interface SpringDataRoamingHubRepository extends ListCrudRepository<RoamingHubEntity, String> {
}
