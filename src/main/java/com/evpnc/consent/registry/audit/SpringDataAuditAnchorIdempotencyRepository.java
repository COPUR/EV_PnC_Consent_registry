package com.evpnc.consent.registry.audit;

import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link AuditAnchorIdempotencyEntity}.
 */
public interface SpringDataAuditAnchorIdempotencyRepository
        extends ListCrudRepository<AuditAnchorIdempotencyEntity, String> {
}
