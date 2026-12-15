package com.evpnc.consent.registry.safeguards;

import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.ListCrudRepository;
import org.springframework.data.repository.query.Param;

/**
 * Spring Data JDBC repository for {@link SafeguardEntity}.
 */
public interface SpringDataSafeguardRepository extends ListCrudRepository<SafeguardEntity, String> {

    List<SafeguardEntity> findByOrderByUpdatedAtDescHubIdAsc(Pageable pageable);

    @Query("SELECT * FROM safeguard_records "
            + "WHERE status <> 'REVOKED' "
            + "AND (status = 'EXPIRED' "
            + "OR (expires_at IS NOT NULL AND expires_at <= :expiryHorizon) "
            + "OR (mechanism = 'KVKK_STANDARD_CONTRACT' AND kvkk_notified_at IS NULL)) "
            + "ORDER BY expires_at ASC, signed_at ASC, hub_id ASC "
            + "LIMIT :limit")
    List<SafeguardEntity> findAlertCandidates(
            @Param("expiryHorizon") OffsetDateTime expiryHorizon,
            @Param("limit") int limit);
}
