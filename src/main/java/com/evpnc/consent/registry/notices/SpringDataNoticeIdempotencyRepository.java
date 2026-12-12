package com.evpnc.consent.registry.notices;

import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link NoticeIdempotencyEntity}.
 */
public interface SpringDataNoticeIdempotencyRepository
        extends ListCrudRepository<NoticeIdempotencyEntity, String> {
}
