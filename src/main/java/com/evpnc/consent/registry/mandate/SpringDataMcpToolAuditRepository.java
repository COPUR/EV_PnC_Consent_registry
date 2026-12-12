package com.evpnc.consent.registry.mandate;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.ListCrudRepository;

/** Spring Data JDBC repository for {@link McpToolAuditEntity}. */
public interface SpringDataMcpToolAuditRepository extends ListCrudRepository<McpToolAuditEntity, UUID> {

    List<McpToolAuditEntity> findAllByOrderByCreatedSequenceDesc();
}
