package com.bf.auth.config;

import com.bf.common.multitenancy.TenantContextHolder;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.UUID;

/**
 * Filter xác thực và phân quyền nội bộ cho auth-service.
 * Hỗ trợ 2 phương thức xác thực:
 * 1. Internal Headers (Forwarded từ API Gateway sau khi đã giải mã JWT):
 *    - X-User-Id: ID của người dùng
 *    - X-User-Role: Vai trò người dùng (vd: OWNER, CASHIER, ADMIN)
 * 2. Bearer Token (Authorization: Bearer <jwt>):
 *    - Giải mã và xác thực chữ ký RS256 trực tiếp bằng RSA public key của auth-service
 *    - Trích xuất sub (User ID), role (Vai trò), tenant_id (Gian hàng)
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InternalAuthFilter extends OncePerRequestFilter {

    public static final String USER_ID_HEADER = "X-User-Id";
    public static final String USER_ROLE_HEADER = "X-User-Role";

    private final RsaKeyProvider rsaKeyProvider;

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
            if (authHeader != null && authHeader.startsWith("Bearer ")) {
                String token = authHeader.substring(7).trim();
                tenantSetByToken = authenticateJwt(token);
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

    private void setAuthenticationContext(String userId, String role) {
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

    private boolean authenticateJwt(String token) {
        try {
            SignedJWT signedJWT = SignedJWT.parse(token);
            JWSVerifier verifier = new RSASSAVerifier(rsaKeyProvider.getPublicKey());
            if (!signedJWT.verify(verifier)) {
                log.warn("Direct JWT signature verification failed");
                return false;
            }

            Date expirationTime = signedJWT.getJWTClaimsSet().getExpirationTime();
            if (expirationTime != null && expirationTime.before(new Date())) {
                log.warn("Direct JWT token is expired");
                return false;
            }

            String userId = signedJWT.getJWTClaimsSet().getSubject();
            String role = signedJWT.getJWTClaimsSet().getStringClaim("role");
            String tenantIdStr = signedJWT.getJWTClaimsSet().getStringClaim("tenant_id");

            boolean setTenant = false;
            if (tenantIdStr != null && TenantContextHolder.getTenantId() == null) {
                try {
                    TenantContextHolder.setTenantId(UUID.fromString(tenantIdStr));
                    setTenant = true;
                } catch (IllegalArgumentException e) {
                    log.warn("Invalid tenant_id format in JWT: {}", tenantIdStr);
                }
            }

            if (userId != null && !userId.isBlank()) {
                setAuthenticationContext(userId, role);
            }

            return setTenant;
        } catch (Exception e) {
            log.warn("Failed to parse or verify direct JWT: {}", e.getMessage());
            return false;
        }
    }
}
