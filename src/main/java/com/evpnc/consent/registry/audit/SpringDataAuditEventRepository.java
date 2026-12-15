package com.evpnc.consent.registry.audit;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link AuditEventEntity}.
 */
public interface SpringDataAuditEventRepository extends ListCrudRepository<AuditEventEntity, UUID> {

    Optional<AuditEventEntity> findTopByOrderBySequenceNumberDesc();

    Slice<AuditEventEntity> findByOrderBySequenceNumberDesc(Pageable pageable);

    Slice<AuditEventEntity> findBySubjectRefOrderBySequenceNumberDesc(String subjectRef, Pageable pageable);

    Slice<AuditEventEntity> findByEventTypeOrderBySequenceNumberDesc(String eventType, Pageable pageable);

    Slice<AuditEventEntity> findBySubjectRefAndEventTypeOrderBySequenceNumberDesc(
            String subjectRef, String eventType, Pageable pageable);

    List<AuditEventEntity> findBySequenceNumberGreaterThanOrderBySequenceNumberAsc(
            long afterSequence, Pageable pageable);

    List<AuditEventEntity> findByOccurredAtGreaterThanEqualAndOccurredAtLessThanOrderBySequenceNumberAsc(
            OffsetDateTime start, OffsetDateTime end, Pageable pageable);
}
