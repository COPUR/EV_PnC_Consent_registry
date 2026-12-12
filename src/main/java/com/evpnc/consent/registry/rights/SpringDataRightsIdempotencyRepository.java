package com.evpnc.consent.registry.rights;

import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link RightsIdempotencyEntity}.
 */
public interface SpringDataRightsIdempotencyRepository
        extends ListCrudRepository<RightsIdempotencyEntity, String> {
}
