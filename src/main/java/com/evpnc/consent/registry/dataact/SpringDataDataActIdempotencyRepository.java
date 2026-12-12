package com.evpnc.consent.registry.dataact;

import org.springframework.data.repository.ListCrudRepository;

/** Spring Data JDBC CRUD repository for {@code data_act_idempotency_entries}. */
public interface SpringDataDataActIdempotencyRepository
        extends ListCrudRepository<DataActIdempotencyEntity, String> {
}
