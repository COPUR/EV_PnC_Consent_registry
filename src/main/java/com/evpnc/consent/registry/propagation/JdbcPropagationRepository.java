package com.evpnc.consent.registry.propagation;

import com.evpnc.consent.registry.persistence.JdbcTimeMapper;
import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JDBC {@link PropagationRepository} isolated per tenant schema.
 */
@Repository
public class JdbcPropagationRepository implements PropagationRepository {

    private final SpringDataPropagationRepository repository;
    private final JdbcAggregateTemplate aggregateTemplate;
    private final TenantSchemaExecutor schemaExecutor;

    public JdbcPropagationRepository(SpringDataPropagationRepository repository,
            JdbcAggregateTemplate aggregateTemplate, TenantSchemaExecutor schemaExecutor) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.aggregateTemplate = Objects.requireNonNull(aggregateTemplate, "aggregateTemplate must not be null");
        this.schemaExecutor = Objects.requireNonNull(schemaExecutor, "schemaExecutor must not be null");
    }

    @Override
    public PropagationTask save(PropagationTask task) {
        Objects.requireNonNull(task, "task must not be null");
        return schemaExecutor.executeInTenantSchemaLocked(task.tenantId(), "propagation", () -> {
            Optional<PropagationTaskEntity> existing = repository.findById(task.taskId());
            if (existing.isEmpty()) {
                Optional<PropagationTaskEntity> duplicate = repository.findByGrantIdAndGrantVersionAndHubId(
                        task.grantId(), task.grantVersion(), task.hubId());
                if (duplicate.isPresent()) {
                    return toDomain(task.tenantId(), duplicate.get());
                }
            }
            long sequence = existing.map(PropagationTaskEntity::createdSequence)
                    .orElseGet(() -> schemaExecutor.nextSequenceValue("seq_propagation_tasks_created"));
            PropagationTaskEntity entity = toEntity(task, sequence);
            if (existing.isPresent()) {
                aggregateTemplate.update(entity);
            } else {
                aggregateTemplate.insert(entity);
            }
            return task;
        });
    }

    @Override
    public Optional<PropagationTask> findByTenantAndId(TenantId tenantId, UUID taskId) {
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> repository.findById(taskId).map(entity -> toDomain(tenantId, entity)));
    }

    @Override
    public Optional<PropagationTask> findByTenantAndGrantVersion(
            TenantId tenantId,
            UUID grantId,
            int grantVersion) {
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> repository.findFirstByGrantIdAndGrantVersionOrderByCreatedSequenceAsc(grantId, grantVersion)
                        .map(entity -> toDomain(tenantId, entity)));
    }

    @Override
    public Optional<PropagationTask> findByTenantAndGrantVersionAndHub(
            TenantId tenantId,
            UUID grantId,
            int grantVersion,
            String hubId) {
        String normalizedHub = hubId == null ? "" : hubId.trim().toLowerCase(Locale.ROOT);
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> repository.findByGrantIdAndGrantVersionAndHubId(grantId, grantVersion, normalizedHub)
                        .map(entity -> toDomain(tenantId, entity)));
    }

    @Override
    public Optional<PropagationTask> findBySiblingCorrelation(
            TenantId tenantId,
            String driverRef,
            String purposeCode,
            String hubId,
            String correlationId) {
        if (tenantId == null || driverRef == null || purposeCode == null
                || hubId == null || correlationId == null || correlationId.isBlank()) {
            return Optional.empty();
        }
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> repository.findFirstByDriverRefAndPurposeCodeAndHubIdAndCorrelationIdOrderByCreatedSequenceAsc(
                                driverRef.trim(),
                                purposeCode.trim().toUpperCase(Locale.ROOT),
                                hubId.trim().toLowerCase(Locale.ROOT),
                                correlationId.trim())
                        .map(entity -> toDomain(tenantId, entity)));
    }

    private static final List<String> ACTIONABLE_STATUS_NAMES = List.of(
            PropagationStatus.PENDING.name(),
            PropagationStatus.FAILED_RETRYABLE.name(),
            PropagationStatus.ESCALATED.name());

    @Override
    public List<PropagationTask> findByTenant(TenantId tenantId) {
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> repository.findAllByOrderByCreatedSequenceAsc().stream()
                        .map(entity -> toDomain(tenantId, entity))
                        .toList());
    }

    @Override
    public List<PropagationTask> findRecentByTenant(TenantId tenantId, int limit) {
        PageRequest page = PageRequest.of(0, Math.max(1, limit));
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> repository.findAllByOrderByCreatedSequenceDesc(page).stream()
                        .map(entity -> toDomain(tenantId, entity))
                        .toList());
    }

    @Override
    public List<PropagationTask> findDispatchCandidates(
            TenantId tenantId, String hubId, Instant attemptAt, int limit) {
        int safeLimit = Math.max(1, limit);
        PageRequest page = PageRequest.of(0, safeLimit);
        String normalizedHub = (hubId == null || hubId.isBlank()) ? null : hubId.trim().toLowerCase(Locale.ROOT);
        OffsetDateTime cutoff = JdbcTimeMapper.toOffsetDateTime(attemptAt);
        return schemaExecutor.executeInTenantSchema(tenantId, () -> {
            List<PropagationTaskEntity> unscheduled = normalizedHub == null
                    ? repository.findByStatusInAndNextAttemptAtIsNullOrderByCreatedSequenceAsc(
                            ACTIONABLE_STATUS_NAMES, page)
                    : repository.findByStatusInAndHubIdAndNextAttemptAtIsNullOrderByCreatedSequenceAsc(
                            ACTIONABLE_STATUS_NAMES, normalizedHub, page);
            List<PropagationTaskEntity> readyRetry = normalizedHub == null
                    ? repository.findByStatusInAndNextAttemptAtLessThanEqualOrderByCreatedSequenceAsc(
                            ACTIONABLE_STATUS_NAMES, cutoff, page)
                    : repository.findByStatusInAndHubIdAndNextAttemptAtLessThanEqualOrderByCreatedSequenceAsc(
                            ACTIONABLE_STATUS_NAMES, normalizedHub, cutoff, page);
            Map<UUID, PropagationTaskEntity> merged = new LinkedHashMap<>();
            unscheduled.forEach(e -> merged.put(e.taskId(), e));
            readyRetry.forEach(e -> merged.putIfAbsent(e.taskId(), e));
            List<PropagationTaskEntity> ordered = new ArrayList<>(merged.values());
            ordered.sort(Comparator.comparingLong(PropagationTaskEntity::createdSequence));
            return ordered.stream()
                    .limit(safeLimit)
                    .map(entity -> toDomain(tenantId, entity))
                    .filter(PropagationTask::isActionable)
                    .toList();
        });
    }

    private static PropagationTaskEntity toEntity(PropagationTask task, long sequence) {
        return new PropagationTaskEntity(task.taskId(), task.grantId(), task.revocationEventId(),
                task.grantVersion(), task.driverRef(), task.hubId(), task.purposeCode(), task.reasonCode(),
                task.status().name(), task.attemptCount(), task.maxAttempts(),
                JdbcTimeMapper.toOffsetDateTime(task.createdAt()), JdbcTimeMapper.toOffsetDateTime(task.dueAt()),
                JdbcTimeMapper.toOffsetDateTime(task.lastAttemptAt()),
                JdbcTimeMapper.toOffsetDateTime(task.deliveredAt()), task.lastError(), task.hubAckReference(),
                task.correlationId(), JdbcTimeMapper.toOffsetDateTime(task.updatedAt()), task.escalated(),
                JdbcTimeMapper.toOffsetDateTime(task.escalatedAt()), task.escalationReason(),
                JdbcTimeMapper.toOffsetDateTime(task.nextAttemptAt()), sequence);
    }

    private static PropagationTask toDomain(TenantId tenantId, PropagationTaskEntity entity) {
        return new PropagationTask(entity.taskId(), tenantId, entity.grantId(), entity.revocationEventId(),
                entity.grantVersion(), entity.driverRef(), entity.hubId(), entity.purposeCode(), entity.reasonCode(),
                PropagationStatus.valueOf(entity.status()), entity.attemptCount(), entity.maxAttempts(),
                JdbcTimeMapper.toInstant(entity.createdAt()), JdbcTimeMapper.toInstant(entity.dueAt()),
                JdbcTimeMapper.toInstant(entity.lastAttemptAt()), JdbcTimeMapper.toInstant(entity.deliveredAt()),
                entity.lastError(), entity.hubAckReference(), entity.correlationId(),
                JdbcTimeMapper.toInstant(entity.updatedAt()), entity.escalated(),
                JdbcTimeMapper.toInstant(entity.escalatedAt()), entity.escalationReason(),
                JdbcTimeMapper.toInstant(entity.nextAttemptAt()));
    }
}
