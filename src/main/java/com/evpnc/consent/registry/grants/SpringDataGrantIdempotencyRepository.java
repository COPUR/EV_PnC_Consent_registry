package com.evpnc.consent.registry.grants;

import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link GrantIdempotencyEntity}.
 */
public interface SpringDataGrantIdempotencyRepository
        extends ListCrudRepository<GrantIdempotencyEntity, String> {
}
