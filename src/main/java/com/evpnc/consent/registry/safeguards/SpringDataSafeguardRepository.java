package com.evpnc.consent.registry.safeguards;

import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link SafeguardEntity}.
 */
public interface SpringDataSafeguardRepository extends ListCrudRepository<SafeguardEntity, String> {

    List<SafeguardEntity> findByOrderByUpdatedAtDescHubIdAsc(Pageable pageable);
}
