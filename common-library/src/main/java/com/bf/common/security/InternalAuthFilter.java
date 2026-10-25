package com.bf.common.security;

import com.bf.common.multitenancy.TenantContextHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

/**
 * Filter xác thực và nạp ngữ cảnh bảo mật nội bộ (SecurityContext) dùng chung cho tất cả Microservices.
 * Hỗ trợ 2 cơ chế:
 * 1. Internal Headers (Từ API Gateway sau khi Gateway đã thẩm định và bóc tách claims):
 *    - X-User-Id: ID của người dùng
 *    - X-User-Role: Vai trò của người dùng (vd: OWNER, MANAGER, STAFF, CASHIER)
 * 2. Standalone Bearer JWT (Dành cho kiểm thử cục bộ / Integration Tests):
 *    - Ủy quyền thẩm định cho JwtDirectAuthenticator (nếu service có đăng ký bean này, vd: auth-service)
 */
@Slf4j
public class InternalAuthFilter extends OncePerRequestFilter {

    public static final String USER_ID_HEADER = "X-User-Id";
    public static final String USER_ROLE_HEADER = "X-User-Role";

    private final JwtDirectAuthenticator jwtDirectAuthenticator;

    public InternalAuthFilter() {
        this.jwtDirectAuthenticator = null;
    }

    @Autowired(required = false)
    public InternalAuthFilter(JwtDirectAuthenticator jwtDirectAuthenticator) {
        this.jwtDirectAuthenticator = jwtDirectAuthenticator;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String userId = request.getHeader(USER_ID_HEADER);
        String role = request.getHeader(USER_ROLE_HEADER);
        boolean tenantSetByToken = false;

        if (userId != null && !userId.isBlank()) {
            setAuthenticationContext(userId.trim(), role);
        } else {
            String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
            if (authHeader != null && authHeader.startsWith("Bearer ") && jwtDirectAuthenticator != null) {
                String token = authHeader.substring(7).trim();
                tenantSetByToken = jwtDirectAuthenticator.authenticate(token);
            }
        }

        try {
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
