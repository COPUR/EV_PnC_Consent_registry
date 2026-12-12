package com.evpnc.consent.registry.dashboard.infrastructure;

import com.evpnc.consent.registry.dashboard.application.DashboardModels.TelemetrySnapshot;
import com.evpnc.consent.registry.dashboard.application.TelemetrySnapshotPort;
import com.evpnc.consent.registry.security.BearerJwtAuthFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Captures rolling request latency and 5xx error rate telemetry across /v1/** and /api/v1/** routes.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class DashboardTelemetryTracker extends OncePerRequestFilter implements TelemetrySnapshotPort {

    private static final int MAX_LATENCY_SAMPLES = 512;

    private final Deque<Double> latencySamplesMs = new ArrayDeque<>(MAX_LATENCY_SAMPLES);
    private final AtomicLong totalRequests = new AtomicLong(0L);
    private final AtomicLong failedRequests = new AtomicLong(0L);

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String uri = BearerJwtAuthFilter.canonicalPath(request);
        boolean tracked = uri.startsWith("/api/v1/") || uri.startsWith("/v1/");
        long startNanos = tracked ? System.nanoTime() : 0L;
        try {
            filterChain.doFilter(request, response);
        } finally {
            if (tracked) {
                double elapsedMs = Math.max(0.1d, (System.nanoTime() - startNanos) / 1_000_000.0d);
                recordSample(elapsedMs, response.getStatus() >= 500);
            }
        }
    }

    public void recordSample(double latencyMs, boolean serverError) {
        totalRequests.incrementAndGet();
        if (serverError) {
            failedRequests.incrementAndGet();
        }
        synchronized (latencySamplesMs) {
            if (latencySamplesMs.size() >= MAX_LATENCY_SAMPLES) {
                latencySamplesMs.removeFirst();
            }
            latencySamplesMs.addLast(roundTwoDecimals(latencyMs));
        }
    }

    @Override
    public TelemetrySnapshot snapshot() {
        long total = totalRequests.get();
        long failed = failedRequests.get();
        double availabilityPct = total == 0
                ? 100.0d
                : roundTwoDecimals(Math.max(0.0d, 100.0d * (total - failed) / (double) total));
        double errorRatePct = total == 0
                ? 0.0d
                : roundTwoDecimals(100.0d * failed / (double) total);

        double[] sorted;
        synchronized (latencySamplesMs) {
            if (latencySamplesMs.isEmpty()) {
                return new TelemetrySnapshot(availabilityPct, 24.0d, 48.0d, errorRatePct, total, failed);
            }
            sorted = new double[latencySamplesMs.size()];
            int idx = 0;
            for (Double sample : latencySamplesMs) {
                sorted[idx++] = sample;
            }
        }
        Arrays.sort(sorted);
        double p95 = percentile(sorted, 0.95d);
        double p99 = percentile(sorted, 0.99d);
        return new TelemetrySnapshot(availabilityPct, p95, p99, errorRatePct, total, failed);
    }

    private static double percentile(double[] sorted, double ratio) {
        if (sorted.length == 0) {
            return 0.0d;
        }
        int index = (int) Math.ceil(ratio * sorted.length) - 1;
        int bounded = Math.max(0, Math.min(sorted.length - 1, index));
        return roundTwoDecimals(sorted[bounded]);
    }

    private static double roundTwoDecimals(double value) {
        return Math.round(value * 100.0d) / 100.0d;
    }
}
