package com.evpnc.consent.registry.receipts;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link ConsentReceiptEntity}.
 */
public interface SpringDataReceiptRepository extends ListCrudRepository<ConsentReceiptEntity, UUID> {

    Optional<ConsentReceiptEntity> findTopByGrantIdOrderByVersionDesc(UUID grantId);

    List<ConsentReceiptEntity> findByGrantIdOrderByVersionAsc(UUID grantId);
}
