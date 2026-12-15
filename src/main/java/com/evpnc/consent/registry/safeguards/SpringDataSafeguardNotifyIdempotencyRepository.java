package com.evpnc.consent.registry.safeguards;

import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link SafeguardNotifyIdempotencyEntity}.
 */
public interface SpringDataSafeguardNotifyIdempotencyRepository
        extends ListCrudRepository<SafeguardNotifyIdempotencyEntity, String> {
}
