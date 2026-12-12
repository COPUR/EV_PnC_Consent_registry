package com.evpnc.consent.registry.dashboard.infrastructure;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Enforces an {@code 'unsafe-inline'}-free Content-Security-Policy and baseline HTTP security
 * headers across every route (HTML UI, static assets, actuator probes, and API/error responses).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class DashboardSecurityHeadersFilter extends OncePerRequestFilter {

    public static final String STRICT_CSP =
            "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; "
                    + "img-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        applySecurityHeaders(response);
        filterChain.doFilter(request, response);
        applySecurityHeaders(response);
    }

    public static void applySecurityHeaders(HttpServletResponse response) {
        response.setHeader("Content-Security-Policy", STRICT_CSP);
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Referrer-Policy", "no-referrer");
        if (response.getHeader(HttpHeaders.CACHE_CONTROL) == null) {
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        }
    }
}
