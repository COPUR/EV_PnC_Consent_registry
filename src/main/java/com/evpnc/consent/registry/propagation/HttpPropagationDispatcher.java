package com.evpnc.consent.registry.propagation;

import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
// Spring Boot 4.1.2 ships Jackson 3 under tools.jackson.databind (verified by ./gradlew check)
import tools.jackson.core.JacksonException;
// Spring Boot 4.1.2 ships Jackson 3 under tools.jackson.databind (verified by ./gradlew check)
import tools.jackson.databind.JsonNode;
// Spring Boot 4.1.2 ships Jackson 3 under tools.jackson.databind (verified by ./gradlew check)
import tools.jackson.databind.ObjectMapper;

/**
 * Fail-closed HTTP webhook {@link PropagationDispatcher} delivering revocation events to roaming
 * partners with bounded connect/request timeouts, redirect protection, and stub fallback.
 */
@Component
@Primary
public class HttpPropagationDispatcher implements PropagationDispatcher, AutoCloseable {

    private static final long MIN_TIMEOUT_MS = 100L;
    private static final int MAX_ERROR_BODY_CHARS = 200;

    private final ObjectMapper objectMapper;
    private final DefaultPropagationDispatcher fallbackDispatcher;
    private final String dispatcherMode;
    private final boolean partnerHttpEnabled;
    private final Map<String, URI> partnerEndpoints;
    private final long timeoutMs;
    private final String serviceBearerToken;
    private final ExecutorService executor;
    private final HttpClient httpClient;

    public HttpPropagationDispatcher(
            ObjectMapper objectMapper,
            String dispatcherMode,
            boolean partnerHttpEnabled,
            String partnerEndpointsConfig,
            long timeoutMs,
            String serviceBearerToken) {
        this(
                objectMapper,
                new DefaultPropagationDispatcher(),
                dispatcherMode,
                partnerHttpEnabled,
                partnerEndpointsConfig,
                timeoutMs,
                serviceBearerToken);
    }

    @Autowired
    public HttpPropagationDispatcher(
            ObjectMapper objectMapper,
            DefaultPropagationDispatcher fallbackDispatcher,
            @Value("${registry.propagation.dispatcher-mode:http}") String dispatcherMode,
            @Value("${registry.propagation.partner-http-enabled:false}") boolean partnerHttpEnabled,
            @Value("${registry.propagation.partner-webhook-urls:}") String partnerEndpointsConfig,
            @Value("${registry.propagation.partner-http-timeout-ms:1500}") long timeoutMs,
            @Value("${registry.propagation.service-bearer-token:}") String serviceBearerToken) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.fallbackDispatcher = Objects.requireNonNull(
                fallbackDispatcher,
                "fallbackDispatcher must not be null");
        if (timeoutMs < MIN_TIMEOUT_MS) {
            throw new IllegalArgumentException(
                    "registry.propagation.partner-http-timeout-ms must be >= " + MIN_TIMEOUT_MS);
        }
        this.dispatcherMode = dispatcherMode == null
                ? "http"
                : dispatcherMode.trim().toLowerCase(Locale.ROOT);
        this.partnerHttpEnabled = partnerHttpEnabled;
        this.partnerEndpoints = parseEndpoints(partnerEndpointsConfig);
        this.timeoutMs = timeoutMs;
        this.serviceBearerToken = serviceBearerToken == null ? "" : serviceBearerToken.trim();
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(timeoutMs))
                .followRedirects(HttpClient.Redirect.NEVER)
                .executor(this.executor)
                .build();
    }

    @Override
    public DispatchResult dispatch(PropagationTask task) {
        Objects.requireNonNull(task, "task must not be null");
        if ("stub".equals(dispatcherMode)) {
            return fallbackDispatcher.dispatch(task);
        }
        String partnerKey = task.hubId().trim().toLowerCase(Locale.ROOT);
        if (!partnerHttpEnabled) {
            if (partnerEndpoints.isEmpty()) {
                return fallbackDispatcher.dispatch(task);
            }
            return DispatchResult.failure(
                    "PARTNER_HTTP_DISABLED: CON_PARTNER_HTTP_ENABLED is false for partner " + partnerKey);
        }
        URI endpoint = partnerEndpoints.get(partnerKey);
        if (endpoint == null) {
            return DispatchResult.failure(
                    "PARTNER_WEBHOOK_URL_MISSING: No webhook endpoint configured for partner " + partnerKey);
        }

        String payload = serializePayload(task);
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofMillis(timeoutMs))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header(TenantRequestResolver.HEADER_TENANT_ID, task.tenantId().value())
                .POST(HttpRequest.BodyPublishers.ofString(payload));
        if (task.correlationId() != null && !task.correlationId().isBlank()) {
            reqBuilder.header(TenantRequestResolver.HEADER_CORRELATION_ID, task.correlationId().trim());
        }
        String authHeader = resolveAuthorizationHeader();
        if (authHeader != null) {
            reqBuilder.header(HttpHeaders.AUTHORIZATION, authHeader);
        }

        try {
            HttpResponse<String> response = httpClient.send(
                    reqBuilder.build(),
                    HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                String ackRef = extractAckReference(response.body(), partnerKey, task);
                return DispatchResult.success(ackRef);
            }
            return DispatchResult.failure("Partner HTTP " + status + ": " + truncate(response.body()));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return DispatchResult.failure("Partner HTTP dispatch interrupted");
        } catch (IOException | IllegalArgumentException ex) {
            String detail = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            return DispatchResult.failure("Partner HTTP error: " + detail);
        }
    }

    @PreDestroy
    @Override
    public void close() {
        httpClient.close();
        executor.close();
    }

    private String serializePayload(PropagationTask task) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taskId", task.taskId());
        body.put("eventId", task.revocationEventId());
        body.put("tenantId", task.tenantId().value());
        body.put("grantId", task.grantId());
        body.put("grantVersion", task.grantVersion());
        body.put("driverRef", task.driverRef());
        body.put("hubId", task.hubId());
        body.put("purposeCode", task.purposeCode());
        body.put("reasonCode", task.reasonCode());
        body.put("revokedAt", task.createdAt());
        body.put("dueAt", task.dueAt());
        body.put("attemptNumber", task.attemptCount() + 1);
        if (task.correlationId() != null && !task.correlationId().isBlank()) {
            body.put("correlationId", task.correlationId());
        }
        return objectMapper.writeValueAsString(body);
    }

    private String extractAckReference(String responseBody, String partnerKey, PropagationTask task) {
        String fallback = "http-ack:" + partnerKey + ":" + task.taskId();
        if (responseBody == null || responseBody.isBlank()) {
            return fallback;
        }
        try {
            JsonNode node = objectMapper.readTree(responseBody);
            if (node != null && node.hasNonNull("ackReference")) {
                String ack = node.get("ackReference").asString("");
                if (!ack.isBlank()) {
                    return ack.trim();
                }
            }
            return fallback;
        } catch (JacksonException ex) {
            return fallback;
        }
    }

    private String resolveAuthorizationHeader() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            HttpServletRequest request = attrs.getRequest();
            String inboundAuth = request.getHeader(HttpHeaders.AUTHORIZATION);
            if (inboundAuth != null && !inboundAuth.isBlank()) {
                return inboundAuth.trim();
            }
        }
        if (serviceBearerToken.isBlank()) {
            return null;
        }
        return serviceBearerToken.regionMatches(true, 0, "Bearer ", 0, 7)
                ? serviceBearerToken
                : "Bearer " + serviceBearerToken;
    }

    private static Map<String, URI> parseEndpoints(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        Map<String, URI> parsed = new LinkedHashMap<>();
        for (String entry : raw.split(",")) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int sep = trimmed.indexOf('=');
            if (sep <= 0 || sep == trimmed.length() - 1) {
                throw new IllegalArgumentException("Invalid partner webhook entry: " + trimmed);
            }
            String partnerId = trimmed.substring(0, sep).trim().toLowerCase(Locale.ROOT);
            String rawUrl = trimmed.substring(sep + 1).trim();
            URI uri = URI.create(rawUrl);
            String scheme = uri.getScheme();
            if (scheme == null
                    || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                    || uri.getHost() == null
                    || uri.getHost().isBlank()) {
                throw new IllegalArgumentException("Invalid partner webhook URL for " + partnerId);
            }
            parsed.put(partnerId, uri);
        }
        return Map.copyOf(parsed);
    }

    private static String truncate(String raw) {
        if (raw == null || raw.isBlank()) {
            return "empty response";
        }
        String clean = raw.replace('\r', ' ').replace('\n', ' ').trim();
        if (clean.length() <= MAX_ERROR_BODY_CHARS) {
            return clean;
        }
        return clean.substring(0, MAX_ERROR_BODY_CHARS);
    }
}
