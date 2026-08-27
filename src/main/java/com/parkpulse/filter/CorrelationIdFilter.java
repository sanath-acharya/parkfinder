package com.parkpulse.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * Assigns every request a correlation ID (reusing an inbound {@code X-Correlation-Id}
 * header if the caller already supplied one, e.g. from an upstream gateway), stores it
 * in SLF4J's MDC so every log line for this request/thread can include it, and echoes
 * it back on the response so a client can quote it when reporting an issue.
 * <p>
 * Runs first (lowest order) so every subsequent filter and the controller itself logs
 * with the correlation ID already in context.
 */
@Component
@Order(CorrelationIdFilter.ORDER)
public class CorrelationIdFilter extends OncePerRequestFilter {

    public static final int ORDER = 1;
    public static final String HEADER_NAME = "X-Correlation-Id";
    public static final String MDC_KEY = "correlationId";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String correlationId = request.getHeader(HEADER_NAME);
        if (correlationId == null || correlationId.isBlank()) {
            correlationId = UUID.randomUUID().toString();
        }

        MDC.put(MDC_KEY, correlationId);
        response.setHeader(HEADER_NAME, correlationId);
        try {
            chain.doFilter(request, response);
        } finally {
            // MDC is thread-local and threads are reused (pooled), so this must always
            // be cleared or a later, unrelated request handled by the same thread would
            // inherit this request's correlation ID.
            MDC.remove(MDC_KEY);
        }
    }
}
