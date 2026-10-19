package com.bf.recipe.multitenancy;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.recipe.dto.ApiResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * Filter chặn HTTP request để xác định ngữ cảnh Tenant:
 * 1. Trích xuất claim 'tenant_id' từ token JWT đã được xác thực (JwtAuthenticationToken).
 * 2. Đọc header 'X-Tenant-Id' (nếu có).
 * 3. Chống tấn công giả mạo chéo tenant: nếu cả hai đều có mà không khớp, chặn với HTTP 403 Forbidden.
 * 4. Thiết lập TenantContextHolder và giải phóng context trong khối finally.
 */
@Component
@Slf4j
public class TenantContextFilter extends OncePerRequestFilter {

    public static final String TENANT_HEADER = "X-Tenant-Id";
    private static final String JWT_TENANT_CLAIM = "tenant_id";

    private final ObjectMapper objectMapper;

    public TenantContextFilter() {
        this(new ObjectMapper().findAndRegisterModules());
    }

    public TenantContextFilter(ObjectMapper objectMapper) {
        this.objectMapper = (objectMapper != null) ? objectMapper : new ObjectMapper().findAndRegisterModules();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {

        UUID jwtTenantId = extractTenantIdFromJwt();
        UUID headerTenantId = null;

        String headerValue = request.getHeader(TENANT_HEADER);
        if (headerValue != null && !headerValue.isBlank()) {
            try {
                headerTenantId = UUID.fromString(headerValue.trim());
            } catch (IllegalArgumentException ex) {
                log.warn("Invalid format for header '{}': {}", TENANT_HEADER, headerValue);
                response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                ApiResponse<Void> apiResponse = ApiResponse.error(HttpServletResponse.SC_BAD_REQUEST, "Invalid " + TENANT_HEADER + " format. Must be a valid UUID.");
                objectMapper.writeValue(response.getOutputStream(), apiResponse);
                return;
            }
        }

        // Kiểm tra chống giả mạo tenant (Cross-tenant spoofing)
        if (jwtTenantId != null && headerTenantId != null && !jwtTenantId.equals(headerTenantId)) {
            log.warn("Tenant ID mismatch detected! Token tenant: {}, Header tenant: {}", jwtTenantId, headerTenantId);
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            ApiResponse<Void> apiResponse = ApiResponse.error(HttpServletResponse.SC_FORBIDDEN, "Cross-tenant access denied: Header X-Tenant-Id does not match authenticated token tenant");
            objectMapper.writeValue(response.getOutputStream(), apiResponse);
            return;
        }

        UUID effectiveTenantId = (jwtTenantId != null) ? jwtTenantId : headerTenantId;
        if (effectiveTenantId != null) {
            TenantContextHolder.setTenantId(effectiveTenantId);
            log.debug("TenantContextHolder bound with tenantId: {} for request: {}", effectiveTenantId, request.getRequestURI());
        }

        try {
            filterChain.doFilter(request, response);
        } finally {
            TenantContextHolder.clear();
            log.trace("TenantContextHolder cleared for thread: {}", Thread.currentThread().getName());
        }
    }

    private UUID extractTenantIdFromJwt() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwtAuth) {
            String tenantClaim = jwtAuth.getToken().getClaimAsString(JWT_TENANT_CLAIM);
            if (tenantClaim != null && !tenantClaim.isBlank()) {
                try {
                    return UUID.fromString(tenantClaim.trim());
                } catch (IllegalArgumentException e) {
                    log.warn("Malformed 'tenant_id' claim in JWT: {}", tenantClaim);
                }
            }
        }
        return null;
    }
}
