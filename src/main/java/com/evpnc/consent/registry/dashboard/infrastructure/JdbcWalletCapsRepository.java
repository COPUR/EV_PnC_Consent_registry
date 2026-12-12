package com.evpnc.consent.registry.dashboard.infrastructure;

import com.evpnc.consent.registry.dashboard.application.DashboardModels.DriverWalletCapsResponse;
import com.evpnc.consent.registry.dashboard.application.WalletCapsRepositoryPort;
import com.evpnc.consent.registry.persistence.JdbcTimeMapper;
import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Spring Data JDBC / Flyway tenant-schema repository for CON-41 driver wallet caps and
 * composite-keyed idempotency entries with cross-pod {@code FOR UPDATE} lock support.
 */
@Repository
public class JdbcWalletCapsRepository implements WalletCapsRepositoryPort {

    private final TenantSchemaExecutor schemaExecutor;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public JdbcWalletCapsRepository(
            TenantSchemaExecutor schemaExecutor,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper) {
        this.schemaExecutor = Objects.requireNonNull(schemaExecutor, "schemaExecutor must not be null");
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    @Override
    public <T> T inWalletCapsLock(TenantId tenantId, Supplier<T> action) {
        return schemaExecutor.executeInTenantSchemaLocked(tenantId, "wallet_caps", action);
    }

    @Override
    public Optional<DriverWalletCapsResponse> findById(TenantId tenantId, String walletId) {
        return schemaExecutor.executeInTenantSchema(tenantId, () -> {
            List<DriverWalletCapsResponse> rows = jdbcTemplate.query(
                    """
                    SELECT wallet_id, tenant_id, driver_ref, ema_id, currency,
                           per_session_cap_aed, monthly_cap_aed, auto_charge_enabled, version, updated_at
                    FROM driver_wallet_caps WHERE wallet_id = ?
                    """,
                    this::mapRow,
                    walletId);
            return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
        });
    }

    @Override
    public void seedIfAbsent(TenantId tenantId, DriverWalletCapsResponse profile) {
        schemaExecutor.executeInTenantSchemaLocked(tenantId, "wallet_caps", () -> {
            Integer existing = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM driver_wallet_caps WHERE wallet_id = ?",
                    Integer.class,
                    profile.walletId());
            if (existing == null || existing == 0) {
                insertWalletRow(profile);
            }
            return null;
        });
    }

    @Override
    public DriverWalletCapsResponse saveWalletCaps(TenantId tenantId, DriverWalletCapsResponse updated) {
        return schemaExecutor.executeInTenantSchema(tenantId, () -> {
            int count = jdbcTemplate.update(
                    """
                    UPDATE driver_wallet_caps
                    SET per_session_cap_aed = ?, monthly_cap_aed = ?, auto_charge_enabled = ?,
                        version = ?, updated_at = ?
                    WHERE wallet_id = ?
                    """,
                    updated.perSessionCapAed(),
                    updated.monthlyCapAed(),
                    updated.autoChargeEnabled(),
                    updated.version(),
                    JdbcTimeMapper.toOffsetDateTime(updated.updatedAt()),
                    updated.walletId());
            if (count == 0) {
                insertWalletRow(updated);
            }
            return updated;
        });
    }

    @Override
    public int countByTenant(TenantId tenantId) {
        return schemaExecutor.executeInTenantSchema(tenantId, () -> {
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM driver_wallet_caps",
                    Integer.class);
            return count == null ? 0 : count;
        });
    }

    @Override
    public Optional<IdempotentCapRecord> findIdempotency(
            TenantId tenantId, String walletId, String idempotencyKey) {
        return schemaExecutor.executeInTenantSchema(tenantId, () -> {
            List<IdempotentCapRecord> rows = jdbcTemplate.query(
                    """
                    SELECT fingerprint, response_json FROM wallet_cap_idempotency
                    WHERE wallet_id = ? AND idempotency_key = ?
                    """,
                    (rs, rowNum) -> {
                        try {
                            DriverWalletCapsResponse resp = objectMapper.readValue(
                                    rs.getString("response_json"), DriverWalletCapsResponse.class);
                            return new IdempotentCapRecord(rs.getString("fingerprint"), resp);
                        } catch (JacksonException ex) {
                            throw new IllegalStateException("Corrupt wallet cap idempotency JSON", ex);
                        }
                    },
                    walletId,
                    idempotencyKey);
            return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
        });
    }

    @Override
    public void saveIdempotency(TenantId tenantId, String walletId, String idempotencyKey,
            String fingerprint, DriverWalletCapsResponse response) {
        schemaExecutor.executeInTenantSchemaVoid(tenantId, () -> {
            String json;
            try {
                json = objectMapper.writeValueAsString(response);
            } catch (JacksonException ex) {
                throw new IllegalStateException("Failed to serialize wallet cap idempotency JSON", ex);
            }
            jdbcTemplate.update(
                    """
                    INSERT INTO wallet_cap_idempotency
                        (wallet_id, idempotency_key, fingerprint, response_json, created_at)
                    VALUES (?, ?, ?, ?, ?)
                    """,
                    walletId,
                    idempotencyKey,
                    fingerprint,
                    json,
                    JdbcTimeMapper.toOffsetDateTime(Instant.now()));
        });
    }

    private void insertWalletRow(DriverWalletCapsResponse row) {
        jdbcTemplate.update(
                """
                INSERT INTO driver_wallet_caps
                    (wallet_id, tenant_id, driver_ref, ema_id, currency,
                     per_session_cap_aed, monthly_cap_aed, auto_charge_enabled, version, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                row.walletId(),
                row.tenantId(),
                row.driverRef(),
                row.emaId(),
                row.currency(),
                row.perSessionCapAed(),
                row.monthlyCapAed(),
                row.autoChargeEnabled(),
                row.version(),
                JdbcTimeMapper.toOffsetDateTime(row.updatedAt()));
    }

    private DriverWalletCapsResponse mapRow(ResultSet rs, int rowNum) throws SQLException {
        OffsetDateTime odt = rs.getObject("updated_at", OffsetDateTime.class);
        return new DriverWalletCapsResponse(
                rs.getString("wallet_id"),
                rs.getString("tenant_id"),
                rs.getString("driver_ref"),
                rs.getString("ema_id"),
                rs.getString("currency"),
                rs.getBigDecimal("per_session_cap_aed"),
                rs.getBigDecimal("monthly_cap_aed"),
                rs.getBoolean("auto_charge_enabled"),
                rs.getInt("version"),
                JdbcTimeMapper.toInstant(odt));
    }
}
