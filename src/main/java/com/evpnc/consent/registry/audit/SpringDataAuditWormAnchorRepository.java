package com.evpnc.consent.registry.audit;

import java.time.LocalDate;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link AuditWormAnchorEntity}.
 */
public interface SpringDataAuditWormAnchorRepository extends ListCrudRepository<AuditWormAnchorEntity, LocalDate> {

    List<AuditWormAnchorEntity> findByOrderByAnchorDateDesc(Pageable pageable);
}
