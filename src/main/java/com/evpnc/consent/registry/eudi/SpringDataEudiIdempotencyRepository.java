package com.evpnc.consent.registry.eudi;

import org.springframework.data.repository.ListCrudRepository;

/** Spring Data JDBC repository for {@code eudi_idempotency_entries}. */
public interface SpringDataEudiIdempotencyRepository extends ListCrudRepository<EudiIdempotencyEntity, String> {
}
