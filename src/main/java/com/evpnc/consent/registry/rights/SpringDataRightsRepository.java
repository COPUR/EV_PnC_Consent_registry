package com.evpnc.consent.registry.rights;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link RightsRequestEntity}.
 */
public interface SpringDataRightsRepository extends ListCrudRepository<RightsRequestEntity, UUID> {

    List<RightsRequestEntity> findAllByOrderByCreatedSequenceDesc();

    Optional<RightsRequestEntity> findTopByOrderByCreatedSequenceDesc();
}
