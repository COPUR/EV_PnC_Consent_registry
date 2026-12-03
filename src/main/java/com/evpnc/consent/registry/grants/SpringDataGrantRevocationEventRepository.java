package com.evpnc.consent.registry.grants;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link GrantRevocationEventEntity}.
 */
public interface SpringDataGrantRevocationEventRepository
        extends ListCrudRepository<GrantRevocationEventEntity, UUID> {

    List<GrantRevocationEventEntity> findAllByOrderByCreatedSequenceAsc();

    Optional<GrantRevocationEventEntity> findTopByOrderByCreatedSequenceDesc();
}
