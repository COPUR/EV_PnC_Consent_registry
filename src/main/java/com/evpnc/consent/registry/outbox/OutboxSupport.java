package com.evpnc.consent.registry.outbox;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Shared validation, traceparent, backoff, CloudEvents header, and outbox enqueue helpers. */
public final class OutboxSupport {

    public static final String PRODUCER_CONSENT_REGISTRY = "consent-registry";
    public static final String AGGREGATE_CONSENT_GRANT = "CONSENT_GRANT";
    public static final String AGGREGATE_PROPAGATION_TASK = "PROPAGATION_TASK";
    public static final String AGGREGATE_SAFEGUARD = "SAFEGUARD";
    public static final String AGGREGATE_CONSENT_NOTICE = "CONSENT_NOTICE";
    public static final String AGGREGATE_RIGHTS_REQUEST = "RIGHTS_REQUEST";

    private static final Pattern QUERY_PATTERN = Pattern.compile("\\?[^\\s]*");
    private static final Pattern USERINFO_PATTERN = Pattern.compile("(https?://)[^\\s/@]+@");
    private static final Pattern TRACE_PATTERN = Pattern.compile("^00-([0-9a-f]{32})-([0-9a-f]{16})-([0-9a-f]{2})$");
    private static final String ZERO_TRACE = "00000000000000000000000000000000";
    private static final String ZERO_SPAN = "0000000000000000";
    private static final HexFormat HEX = HexFormat.of();
    private static final SecureRandom RANDOM = new SecureRandom();

    private OutboxSupport() { }

    public static String sanitizeError(String errorDetail) {
        if (errorDetail == null || errorDetail.isBlank()) { return "Outbox publish failed"; }
        String collapsed = errorDetail.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim();
        String scrubbed = USERINFO_PATTERN.matcher(QUERY_PATTERN.matcher(collapsed).replaceAll("")).replaceAll("$1");
        return scrubbed.length() <= 512 ? scrubbed : scrubbed.substring(0, 512);
    }

    public static long computeBackoffMs(int attempts, long retryDelayMs, long maxRetryDelayMs) {
        long base = Math.max(500L, retryDelayMs);
        long cap = maxRetryDelayMs > 0L ? Math.min(5000L, Math.max(base, maxRetryDelayMs)) : 5000L;
        return Math.min(cap, Math.max(500L, base << Math.min(Math.max(attempts - 1, 0), 4)));
    }

    public static String resolveOrGenerateTraceparent(String candidate) {
        if (candidate != null && !candidate.isBlank()) {
            String norm = candidate.trim().toLowerCase(Locale.ROOT);
            var m = TRACE_PATTERN.matcher(norm);
            if (m.matches() && !ZERO_TRACE.equals(m.group(1)) && !ZERO_SPAN.equals(m.group(2))) { return norm; }
        }
        return "00-" + HEX.formatHex(randomNonZero(16)) + "-" + HEX.formatHex(randomNonZero(8)) + "-01";
    }

    public static String currentRequestCorrelationId(String fallback) {
        String h = requestHeader("X-Correlation-Id"); return h != null ? h : fallback;
    }
    public static List<String> parseCsv(String raw, String defaultEntry) {
        Set<String> items = new LinkedHashSet<>();
        if (raw != null && !raw.isBlank()) {
            for (String token : raw.split(",")) { if (!token.isBlank()) { items.add(token.trim()); } }
        }
        if (items.isEmpty() && defaultEntry != null && !defaultEntry.isBlank()) { items.add(defaultEntry.trim()); }
        return List.copyOf(items);
    }
    public static Map<String, Object> orderedMap(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) { out.put(String.valueOf(kv[i]), kv[i + 1]); }
        return out;
    }
    public static void applyDefaultCloudEventHeaders(Map<String, String> target, UUID eventId, String topic,
            Instant occurredAt, UUID aggregateId, String traceparent, String correlationId, UUID mandateGrantId,
            String tenantId, boolean overwrite) {
        String corr = (correlationId != null && !correlationId.isBlank()) ? correlationId : eventId.toString();
        Map<String, String> base = new LinkedHashMap<>();
        base.put("ce_specversion", "1.0");
        base.put("ce_type", topic);
        base.put("ce_source", "urn:evpnc:service:consent-registry");
        base.put("ce_time", occurredAt.toString());
        base.put("ce_subject", aggregateId.toString());
        base.put("correlationid", corr);
        if (mandateGrantId != null) {
            base.put("mandateid", "mnd-" + mandateGrantId.toString().substring(0, 8));
        }
        if (overwrite) { target.putAll(base); } else { base.forEach(target::putIfAbsent); }
        target.put("ce_id", eventId.toString());
        target.put("traceparent", traceparent);
        target.put("dataclass", "pseudonymous");
        target.put("tenant_id", tenantId.toLowerCase(Locale.ROOT));
    }
    public static void enqueueEvent(OutboxRepository repo, ObjectMapper mapper, String tenantId,
            String aggregateType, UUID aggregateId, long aggregateVersion, String driverRef, UUID eventId,
            String eventType, String topic, String partitionKey, Map<String, Object> payload,
            String correlationId, UUID grantId, int maxAttempts, Instant occurredAt) {
        if (repo == null) { return; }
        String traceparent = resolveOrGenerateTraceparent(requestHeader("traceparent"));
        Map<String, String> headers = new LinkedHashMap<>();
        applyDefaultCloudEventHeaders(headers, eventId, topic, occurredAt, aggregateId,
                traceparent, correlationId, grantId, tenantId, true);
        repo.insertIdempotent(OutboxEvent.pending(PRODUCER_CONSENT_REGISTRY, tenantId, aggregateType, aggregateId,
                aggregateVersion, driverRef, eventId, eventType, topic, partitionKey,
                writeJson(mapper, payload, eventType), writeJson(mapper, headers, eventType + " headers"),
                correlationId, traceparent, maxAttempts, occurredAt));
    }
    private static String requestHeader(String name) {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            String v = attrs.getRequest().getHeader(name);
            if (v != null && !v.isBlank()) { return v.trim(); }
        }
        return null;
    }
    private static String writeJson(ObjectMapper mapper, Object value, String context) {
        try { return mapper.writeValueAsString(value); }
        catch (JacksonException ex) { throw new IllegalStateException("Failed serializing " + context, ex); }
    }
    private static byte[] randomNonZero(int len) {
        byte[] bytes = new byte[len];
        for (boolean ok = false; !ok; ) {
            RANDOM.nextBytes(bytes);
            for (byte b : bytes) { if (b != 0) { ok = true; break; } }
        }
        return bytes;
    }
}
