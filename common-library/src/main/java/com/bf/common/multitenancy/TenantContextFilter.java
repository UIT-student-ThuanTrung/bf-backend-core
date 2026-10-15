package com.bf.common.multitenancy;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * Filter chặn mọi HTTP request để đọc header 'X-Tenant-Id',
 * thiết lập TenantContextHolder và giải phóng context trong khối finally.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class TenantContextFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TenantContextFilter.class);

    public static final String TENANT_HEADER = "X-Tenant-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String headerValue = request.getHeader(TENANT_HEADER);

        if (headerValue != null && !headerValue.isBlank()) {
            try {
                UUID tenantId = UUID.fromString(headerValue.trim());
                TenantContextHolder.setTenantId(tenantId);
                log.debug("TenantContextHolder bound with tenantId: {} from header {}", tenantId, TENANT_HEADER);
            } catch (IllegalArgumentException ex) {
                log.warn("Invalid format for header '{}': {}", TENANT_HEADER, headerValue);
                response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Invalid " + TENANT_HEADER + " format. Must be a valid UUID.");
                return;
            }
        }

        try {
            filterChain.doFilter(request, response);
        } finally {
            TenantContextHolder.clear();
            log.trace("TenantContextHolder cleared for thread: {}", Thread.currentThread().getName());
        }
    }
}
