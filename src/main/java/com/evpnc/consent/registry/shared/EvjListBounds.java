package com.evpnc.consent.registry.shared;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.TimeUnit;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

/**
 * Shared Twelve-Factor pagination bounds and Micrometer list-latency helper for EV-J read APIs.
 */
public final class EvjListBounds {

    private EvjListBounds() {
    }

    /**
     * Validates optional page and size bounds against configured limits and returns a {@link Pageable}.
     *
     * @param page optional zero-based page index
     * @param size optional page size
     * @param defaultPageSize default page size when {@code size} is null
     * @param maxListWindow maximum allowed page size
     * @return validated {@link Pageable}
     */
    public static Pageable toPageRequest(Integer page, Integer size, int defaultPageSize, int maxListWindow) {
        int safeWindow = Math.max(1, maxListWindow);
        int safeDefault = Math.min(Math.max(1, defaultPageSize), safeWindow);
        int effectivePage = page == null ? 0 : page;
        int effectiveSize = size == null ? safeDefault : size;
        if (effectivePage < 0 || effectiveSize < 1 || effectiveSize > safeWindow) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "INVALID_LIST_BOUNDS",
                    "List pagination requires page >= 0 and 1 <= size <= " + safeWindow);
        }
        return PageRequest.of(effectivePage, effectiveSize);
    }

    /**
     * Records a list-endpoint latency sample on {@code evpnc.registry.evj.list} when telemetry is present.
     *
     * @param meterRegistry optional Micrometer registry
     * @param endpoint endpoint identifier tag
     * @param startedNanos start timestamp from {@link System#nanoTime()}
     */
    public static void recordListLatency(MeterRegistry meterRegistry, String endpoint, long startedNanos) {
        if (meterRegistry == null) {
            return;
        }
        long elapsedNanos = Math.max(0L, System.nanoTime() - startedNanos);
        Timer.builder("evpnc.registry.evj.list")
                .tag("endpoint", endpoint)
                .register(meterRegistry)
                .record(elapsedNanos, TimeUnit.NANOSECONDS);
    }
}
