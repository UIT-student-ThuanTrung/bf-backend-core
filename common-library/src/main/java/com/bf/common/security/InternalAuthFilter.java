package com.bf.common.security;

import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.List;

/**
 * Filter xác thực và nạp ngữ cảnh bảo mật nội bộ (SecurityContext) dùng chung cho tất cả Microservices.
 * Hỗ trợ 2 cơ chế:
 * 1. Internal Headers (Từ API Gateway sau khi Gateway đã thẩm định và bóc tách claims):
 *    - X-Internal-Secret: Khóa bí mật dùng chung giữa Gateway và Microservices chống giả mạo
 *    - X-User-Id: ID của người dùng
 *    - X-User-Role: Vai trò của người dùng (vd: OWNER, MANAGER, STAFF, CASHIER)
 *    - X-Branch-Id: Chi nhánh đang làm việc
 * 2. Standalone Bearer JWT (Dành cho kiểm thử cục bộ / Integration Tests):
 *    - Ủy quyền thẩm định cho JwtDirectAuthenticator (nếu service có đăng ký bean này, vd: auth-service)
 */
@Slf4j
public class InternalAuthFilter extends OncePerRequestFilter {

    public static final String USER_ID_HEADER = "X-User-Id";
    public static final String USER_ROLE_HEADER = "X-User-Role";
    public static final String USER_NAME_HEADER = "X-User-Name";
    public static final String INTERNAL_SECRET_HEADER = "X-Internal-Secret";
    public static final String BRANCH_ID_HEADER = "X-Branch-Id";

    private final JwtDirectAuthenticator jwtDirectAuthenticator;
    private final String expectedSecretKey;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    public InternalAuthFilter() {
        this(null, null);
    }

    public InternalAuthFilter(JwtDirectAuthenticator jwtDirectAuthenticator) {
        this(jwtDirectAuthenticator, null);
    }

    @Autowired(required = false)
    public InternalAuthFilter(
            @Autowired(required = false) JwtDirectAuthenticator jwtDirectAuthenticator,
            @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:}}") String expectedSecretKey) {
        this.jwtDirectAuthenticator = jwtDirectAuthenticator;
        this.expectedSecretKey = expectedSecretKey;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String userId = request.getHeader(USER_ID_HEADER);
        String role = request.getHeader(USER_ROLE_HEADER);
        String internalSecret = request.getHeader(INTERNAL_SECRET_HEADER);
        boolean tenantSetByToken = false;

        try {
            if ((userId != null && !userId.isBlank()) || (role != null && !role.isBlank())) {
                String effectiveUserId = (userId != null && !userId.isBlank()) ? userId.trim() : "system-internal-user";
                // Xác thực chữ ký bí mật của Gateway (Shared Secret Handshake)
                if (expectedSecretKey == null || expectedSecretKey.isBlank()
                        || internalSecret == null || internalSecret.isBlank()
                        || Collections.list(request.getHeaders(INTERNAL_SECRET_HEADER)).size() != 1
                        || !MessageDigest.isEqual(expectedSecretKey.getBytes(StandardCharsets.UTF_8),
                                internalSecret.getBytes(StandardCharsets.UTF_8))) {
                    log.warn("[SECURITY ALERT] Rejecting request with spoofed internal headers (missing or invalid {}) from IP: {}",
                            INTERNAL_SECRET_HEADER, request.getRemoteAddr());
                    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                    ApiResponse<Void> apiResponse = ApiResponse.error(
                            HttpStatus.UNAUTHORIZED.value(),
                            "Unauthorized: Invalid or missing internal gateway secret"
                    );
                    objectMapper.writeValue(response.getOutputStream(), apiResponse);
                    return;
                }
                setAuthenticationContext(effectiveUserId, role);
            } else {
                String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
                if (authHeader != null && authHeader.startsWith("Bearer ") && jwtDirectAuthenticator != null) {
                    String token = authHeader.substring(7).trim();
                    tenantSetByToken = jwtDirectAuthenticator.authenticate(token);
                }
            }

            filterChain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
            if (tenantSetByToken) {
                TenantContextHolder.clear();
            }
        }
    }

    public static void setAuthenticationContext(String userId, String role) {
        List<SimpleGrantedAuthority> authorities;
        if (role != null && !role.isBlank()) {
            String authorityName = role.startsWith("ROLE_") ? role : "ROLE_" + role;
            authorities = List.of(new SimpleGrantedAuthority(authorityName));
        } else {
            authorities = Collections.emptyList();
        }

        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(userId, null, authorities);
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }
}
