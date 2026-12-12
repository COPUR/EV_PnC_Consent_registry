package com.evpnc.consent.registry.mandate;

import org.springframework.data.repository.ListCrudRepository;

/** Spring Data JDBC repository for {@link MandateIdempotencyEntity}. */
public interface SpringDataMandateIdempotencyRepository extends ListCrudRepository<MandateIdempotencyEntity, String> {
}
