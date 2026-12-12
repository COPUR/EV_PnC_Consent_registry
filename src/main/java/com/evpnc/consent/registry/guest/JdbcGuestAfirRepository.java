package com.evpnc.consent.registry.guest;

import com.evpnc.consent.registry.guest.GuestAfirModels.AdHocChannelResponse;
import com.evpnc.consent.registry.guest.GuestAfirModels.GuestPreauthResponse;
import com.evpnc.consent.registry.guest.GuestAfirModels.GuestQuoteResponse;
import com.evpnc.consent.registry.guest.GuestAfirModels.IdempotentGuestRecord;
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
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Spring Data JDBC repository for AFIR guest ad-hoc channels, quotes, preauths, and idempotency. */
@Repository
public class JdbcGuestAfirRepository implements GuestAfirRepositoryPort {

    private static final String LEGAL_BASIS = "AFIR_AD_HOC_STATUTORY";

    private final TenantSchemaExecutor schemaExecutor;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public JdbcGuestAfirRepository(
            TenantSchemaExecutor schemaExecutor,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper) {
        this.schemaExecutor = Objects.requireNonNull(schemaExecutor, "schemaExecutor must not be null");
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    @Override
    public <T> T inGuestLock(TenantId tenantId, Supplier<T> action) {
        return schemaExecutor.executeInTenantSchemaLocked(tenantId, "guest_afir", action);
    }

    @Override
    public Optional<AdHocChannelResponse> findChannel(TenantId tenantId, String evseUid) {
        return schemaExecutor.executeInTenantSchema(tenantId, () -> {
            List<AdHocChannelResponse> rows = jdbcTemplate.query(
                    """
                    SELECT evse_uid, tenant_id, unit_price_per_kwh, currency, session_fee, vat_included, updated_at
                    FROM guest_afir_channels WHERE evse_uid = ?
                    """,
                    this::mapChannel,
                    evseUid);
            return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
        });
    }

    @Override
    public void saveChannel(TenantId tenantId, AdHocChannelResponse ch) {
        schemaExecutor.executeInTenantSchemaVoid(tenantId, () -> {
            int updated = jdbcTemplate.update(
                    """
                    UPDATE guest_afir_channels
                    SET unit_price_per_kwh = ?, currency = ?, session_fee = ?, vat_included = ?, updated_at = ?
                    WHERE evse_uid = ?
                    """,
                    ch.unitPricePerKwh(), ch.currency(), ch.sessionFee(), ch.vatIncluded(),
                    JdbcTimeMapper.toOffsetDateTime(ch.updatedAt()), ch.evseUid());
            if (updated == 0) {
                jdbcTemplate.update(
                        """
                        INSERT INTO guest_afir_channels
                            (evse_uid, tenant_id, unit_price_per_kwh, currency, session_fee, vat_included, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        """,
                        ch.evseUid(), ch.tenantId(), ch.unitPricePerKwh(), ch.currency(),
                        ch.sessionFee(), ch.vatIncluded(), JdbcTimeMapper.toOffsetDateTime(ch.updatedAt()));
            }
        });
    }

    @Override
    public Optional<GuestQuoteResponse> findQuote(TenantId tenantId, UUID quoteId) {
        return schemaExecutor.executeInTenantSchema(tenantId, () -> {
            List<GuestQuoteResponse> rows = jdbcTemplate.query(
                    """
                    SELECT quote_id, tenant_id, evse_uid, unit_price_per_kwh, session_fee,
                           max_amount, currency, vat_included, expires_at
                    FROM guest_afir_quotes WHERE quote_id = ?
                    """,
                    this::mapQuote,
                    quoteId);
            return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
        });
    }

    @Override
    public void saveQuote(TenantId tenantId, GuestQuoteResponse q) {
        schemaExecutor.executeInTenantSchemaVoid(tenantId, () -> jdbcTemplate.update(
                """
                INSERT INTO guest_afir_quotes
                    (quote_id, tenant_id, evse_uid, unit_price_per_kwh, session_fee,
                     max_amount, currency, vat_included, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                q.quoteId(), q.tenantId(), q.evseUid(), q.unitPricePerKwh(), q.sessionFee(),
                q.maxAmount(), q.currency(), q.vatIncluded(), JdbcTimeMapper.toOffsetDateTime(q.expiresAt())));
    }

    @Override
    public Optional<GuestPreauthResponse> findPreauth(TenantId tenantId, UUID preauthId) {
        return schemaExecutor.executeInTenantSchema(tenantId, () -> {
            List<GuestPreauthResponse> rows = jdbcTemplate.query(
                    """
                    SELECT preauth_id, quote_id, tenant_id, evse_uid, payment_id, payment_method,
                           authorized_amount, captured_amount, currency, status, updated_at
                    FROM guest_afir_preauths WHERE preauth_id = ?
                    """,
                    this::mapPreauth,
                    preauthId);
            return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
        });
    }

    @Override
    public void savePreauth(TenantId tenantId, GuestPreauthResponse p) {
        schemaExecutor.executeInTenantSchemaVoid(tenantId, () -> {
            int updated = jdbcTemplate.update(
                    """
                    UPDATE guest_afir_preauths
                    SET captured_amount = ?, status = ?, updated_at = ?
                    WHERE preauth_id = ?
                    """,
                    p.capturedAmount(), p.status(), JdbcTimeMapper.toOffsetDateTime(p.updatedAt()), p.preauthId());
            if (updated == 0) {
                jdbcTemplate.update(
                        """
                        INSERT INTO guest_afir_preauths
                            (preauth_id, quote_id, tenant_id, evse_uid, payment_id, payment_method,
                             authorized_amount, captured_amount, currency, status, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                        p.preauthId(), p.quoteId(), p.tenantId(), p.evseUid(), p.paymentId(),
                        p.paymentMethod(), p.authorizedAmount(), p.capturedAmount(), p.currency(),
                        p.status(), JdbcTimeMapper.toOffsetDateTime(p.updatedAt()));
            }
        });
    }

    @Override
    public <T> Optional<IdempotentGuestRecord<T>> findIdempotency(
            TenantId tenantId, String scopeKey, String idempotencyKey, Class<T> responseType) {
        return schemaExecutor.executeInTenantSchema(tenantId, () -> {
            List<IdempotentGuestRecord<T>> rows = jdbcTemplate.query(
                    """
                    SELECT fingerprint, response_json FROM guest_afir_idempotency
                    WHERE scope_key = ? AND idempotency_key = ?
                    """,
                    (rs, rowNum) -> {
                        try {
                            T resp = objectMapper.readValue(rs.getString("response_json"), responseType);
                            return new IdempotentGuestRecord<>(rs.getString("fingerprint"), resp);
                        } catch (JacksonException ex) {
                            throw new IllegalStateException("Corrupt guest AFIR idempotency JSON", ex);
                        }
                    },
                    scopeKey,
                    idempotencyKey);
            return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
        });
    }

    @Override
    public void saveIdempotency(
            TenantId tenantId, String scopeKey, String idempotencyKey, String fingerprint, Object response) {
        schemaExecutor.executeInTenantSchemaVoid(tenantId, () -> {
            String json;
            try {
                json = objectMapper.writeValueAsString(response);
            } catch (JacksonException ex) {
                throw new IllegalStateException("Failed to serialize guest AFIR idempotency JSON", ex);
            }
            jdbcTemplate.update(
                    """
                    INSERT INTO guest_afir_idempotency
                        (scope_key, idempotency_key, fingerprint, response_json, created_at)
                    VALUES (?, ?, ?, ?, ?)
                    """,
                    scopeKey, idempotencyKey, fingerprint, json, JdbcTimeMapper.toOffsetDateTime(Instant.now()));
        });
    }

    private AdHocChannelResponse mapChannel(ResultSet rs, int rowNum) throws SQLException {
        return new AdHocChannelResponse(
                rs.getString("evse_uid"),
                rs.getString("tenant_id"),
                rs.getBigDecimal("unit_price_per_kwh"),
                rs.getString("currency"),
                rs.getBigDecimal("session_fee"),
                rs.getBoolean("vat_included"),
                LEGAL_BASIS,
                false,
                false,
                JdbcTimeMapper.toInstant(rs.getObject("updated_at", OffsetDateTime.class)));
    }

    private GuestQuoteResponse mapQuote(ResultSet rs, int rowNum) throws SQLException {
        return new GuestQuoteResponse(
                rs.getObject("quote_id", UUID.class),
                rs.getString("tenant_id"),
                rs.getString("evse_uid"),
                rs.getBigDecimal("unit_price_per_kwh"),
                rs.getBigDecimal("session_fee"),
                rs.getBigDecimal("max_amount"),
                rs.getString("currency"),
                rs.getBoolean("vat_included"),
                LEGAL_BASIS,
                true,
                JdbcTimeMapper.toInstant(rs.getObject("expires_at", OffsetDateTime.class)));
    }

    private GuestPreauthResponse mapPreauth(ResultSet rs, int rowNum) throws SQLException {
        return new GuestPreauthResponse(
                rs.getObject("preauth_id", UUID.class),
                rs.getObject("quote_id", UUID.class),
                rs.getString("tenant_id"),
                rs.getString("evse_uid"),
                rs.getString("payment_id"),
                rs.getString("payment_method"),
                rs.getBigDecimal("authorized_amount"),
                rs.getBigDecimal("captured_amount"),
                rs.getString("currency"),
                rs.getString("status"),
                LEGAL_BASIS,
                false,
                JdbcTimeMapper.toInstant(rs.getObject("updated_at", OffsetDateTime.class)));
    }
}
