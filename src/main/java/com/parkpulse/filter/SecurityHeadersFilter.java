package com.parkpulse.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Baseline security response headers. This is a read-only public-data API with no
 * authentication, so the highest-value, lowest-risk hardening is a small set of
 * defense-in-depth headers rather than a full auth/authorization layer — see
 * DESIGN.md "Security" for why full OAuth/API keys were judged out of scope for this
 * assignment.
 */
@Component
@Order(SecurityHeadersFilter.ORDER)
public class SecurityHeadersFilter extends OncePerRequestFilter {

    public static final int ORDER = RequestLoggingFilter.ORDER + 1;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // Prevent MIME-sniffing of the JSON response into an executable content type.
        response.setHeader("X-Content-Type-Options", "nosniff");
        // This API is never meant to be framed; blocks clickjacking of any HTML error pages.
        response.setHeader("X-Frame-Options", "DENY");
        // Don't leak the full request URL (which includes lat/lng) to third-party referrers.
        response.setHeader("Referrer-Policy", "no-referrer");
        // Explicitly opt out of browser features irrelevant to a server-side API.
        response.setHeader("Permissions-Policy", "geolocation=(), camera=(), microphone=()");

        chain.doFilter(request, response);
    }
}
