package com.evpnc.consent.registry.notices;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link ConsentNoticeEntity}.
 */
public interface SpringDataNoticeRepository extends ListCrudRepository<ConsentNoticeEntity, UUID> {

    List<ConsentNoticeEntity> findAllByOrderByCreatedSequenceDesc();

    List<ConsentNoticeEntity> findByPurposeCodeOrderByCreatedSequenceDesc(String purposeCode);

    Optional<ConsentNoticeEntity> findTopByPurposeCodeAndLanguageAndStatusOrderByCreatedSequenceDesc(
            String purposeCode, String language, String status);
}
