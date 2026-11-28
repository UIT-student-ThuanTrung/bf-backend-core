package com.bf.common.multitenancy;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * Filter chặn mọi HTTP request để đọc header 'X-Tenant-Id' và 'X-Branch-Id',
 * thiết lập TenantContextHolder và giải phóng context trong khối finally.
 */
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class TenantContextFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TenantContextFilter.class);

    public static final String TENANT_HEADER = "X-Tenant-Id";
    public static final String BRANCH_HEADER = "X-Branch-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        try {
            String tenantHeaderValue = request.getHeader(TENANT_HEADER);
            String branchHeaderValue = request.getHeader(BRANCH_HEADER);

            if (tenantHeaderValue != null && !tenantHeaderValue.isBlank()) {
                try {
                    UUID tenantId = UUID.fromString(tenantHeaderValue.trim());
                    TenantContextHolder.setTenantId(tenantId);
                    log.debug("TenantContextHolder bound with tenantId: {} from header {}", tenantId, TENANT_HEADER);
                } catch (IllegalArgumentException ex) {
                    log.warn("Invalid format for header '{}': {}", TENANT_HEADER, tenantHeaderValue);
                    response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Invalid " + TENANT_HEADER + " format. Must be a valid UUID.");
                    return;
                }
            }

            if (branchHeaderValue != null && !branchHeaderValue.isBlank()) {
                try {
                    UUID branchId = UUID.fromString(branchHeaderValue.trim());
                    TenantContextHolder.setBranchId(branchId);
                    log.debug("TenantContextHolder bound with branchId: {} from header {}", branchId, BRANCH_HEADER);
                } catch (IllegalArgumentException ex) {
                    log.warn("Invalid format for header '{}': {}", BRANCH_HEADER, branchHeaderValue);
                    response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Invalid " + BRANCH_HEADER + " format. Must be a valid UUID.");
                    return;
                }
            }

            filterChain.doFilter(request, response);
        } finally {
            TenantContextHolder.clear();
            log.trace("TenantContextHolder cleared for thread: {}", Thread.currentThread().getName());
        }
    }
}
