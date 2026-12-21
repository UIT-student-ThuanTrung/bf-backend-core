package com.bf.auth.config;

import com.bf.auth.exception.RevocationOperationException;
import com.bf.auth.service.AccessVerificationService;
import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jwt.SignedJWT;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.server.PathContainer;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

@Component
public class AccessRevocationFilter extends OncePerRequestFilter {
    public static final String ADMISSION_STARTED =
            AccessRevocationFilter.class.getName() + ".started";
    private static final PathPatternParser ROUTES = PathPatternParser.defaultInstance;
    private static final PathPattern API = ROUTES.parse("/api/**");
    private static final PathPattern LOGOUT = ROUTES.parse("/api/v1/auth/logout");
    private static final PathPattern REFRESH = ROUTES.parse("/api/v1/auth/refresh");
    private static final PathPattern STAFF_REFRESH = ROUTES.parse("/api/v1/auth/staffs/refresh");
    private static final PathPattern RECEIPT_LOOKUP =
            ROUTES.parse("/api/v1/auth/receipt-approvals/{id:[a-fA-F0-9-]{36}}");
    private static final List<PathPattern> PUBLIC_PATHS =
            List.of(
                            "/api/v1/auth/registration/**",
                            "/api/v1/platform/auth/**",
                            "/api/v1/auth/login",
                            "/api/v1/auth/staffs/login",
                            "/api/v1/auth/tenants/resolve",
                            "/api/v1/auth/reset-password",
                            "/api/v1/auth/reset-password/validate",
                            "/api/v1/auth/forgot-password",
                            "/api/v1/auth/.well-known/jwks.json")
                    .stream()
                    .map(ROUTES::parse)
                    .toList();

    private static final List<PathPattern> PUBLIC_OWNER_MFA_POSTS = List.of(
                    "/api/v1/auth/owner-mfa/login",
                    "/api/v1/auth/owner-mfa/verify",
                    "/api/v1/auth/owner-mfa/recovery",
                    "/api/v1/auth/owner-mfa/re-enrollment",
                    "/api/v1/auth/owner-mfa/re-enrollment/confirm").stream().map(ROUTES::parse).toList();

    public static final String OWNER_ADMISSION_ATTRIBUTE = AccessRevocationFilter.class.getName() + ".ownerAdmission";

    public record OwnerAdmission(String userId, long revision) {}

    /** Stamp before existing local JWT authentication; attributes are server-owned. */
    public static final class AdmissionStart extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(
                HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws IOException, ServletException {
            request.setAttribute(ADMISSION_STARTED, System.nanoTime());
            chain.doFilter(request, response);
        }
    }

    private final AccessVerificationService service;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    public AccessRevocationFilter(AccessVerificationService service) {
        this.service = service;
    }

    static boolean requiresVerification(String method, String path) {
        return requiresVerification(method, PathContainer.parsePath(path));
    }

    private static boolean requiresVerification(String method, PathContainer path) {
        return API.matches(path)
                && !"OPTIONS".equals(method)
                && !("POST".equals(method) && (LOGOUT.matches(path)
                        || REFRESH.matches(path) || STAFF_REFRESH.matches(path)
                        || PUBLIC_OWNER_MFA_POSTS.stream().anyMatch(pattern -> pattern.matches(path))))
                && PUBLIC_PATHS.stream().noneMatch(pattern -> pattern.matches(path));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest q, HttpServletResponse r, FilterChain chain)
            throws IOException, ServletException {
        PathContainer path = ServletRequestPathUtils.parse(q).pathWithinApplication();
        if (!requiresVerification(q.getMethod(), path)) {
            chain.doFilter(q, r);
            return;
        }
        String bearer = q.getHeader("Authorization");
        // Preserve the existing machine receipt lookup, never human management admission.
        if (bearer == null && "GET".equals(q.getMethod()) && RECEIPT_LOOKUP.matches(path)) {
            chain.doFilter(q, r);
            return;
        }
        try {
            if (bearer == null || !bearer.regionMatches(true, 0, "Bearer ", 0, 7)) {
                throw new RevocationOperationException(401);
            }
            Object admission = q.getAttribute(ADMISSION_STARTED);
            if (!(admission instanceof Long started)
                    || System.nanoTime() - started >= TimeUnit.SECONDS.toNanos(1)) {
                throw new RevocationOperationException(503);
            }
            var decision =
                    service.verify(bearer.substring(7).trim(), q.getMethod(), path.value(), "AUTH");
            try {
                var claims = SignedJWT.parse(bearer.substring(7).trim()).getJWTClaimsSet();
                var authentication = SecurityContextHolder.getContext().getAuthentication();
                String signedRole = claims.getStringClaim("role");
                if (authentication == null
                        || !authentication.getName().equals(claims.getSubject())
                        || authentication.getAuthorities().stream()
                                .noneMatch(a -> a.getAuthority().equals("ROLE_" + signedRole))) {
                    throw new RevocationOperationException(401);
                }
                if (TenantContextHolder.getTenantId() != null
                        && !Objects.equals(
                                TenantContextHolder.getTenantId().toString(),
                                claims.getStringClaim("tenant_id"))) {
                    throw new RevocationOperationException(401);
                }
                if (TenantContextHolder.getBranchId() != null
                        && !Objects.equals(
                                TenantContextHolder.getBranchId().toString(),
                                claims.getStringClaim("branch_id"))) {
                    throw new RevocationOperationException(401);
                }
                if ("OWNER".equals(signedRole)) {
                    q.setAttribute(OWNER_ADMISSION_ATTRIBUTE,
                            new OwnerAdmission(claims.getSubject(), claims.getLongClaim("security_revision")));
                }
            } catch (RevocationOperationException e) {
                throw e;
            } catch (Exception malformed) {
                throw new RevocationOperationException(401);
            }
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            if (decision == null || elapsed >= 1000 || elapsed >= decision.validForMillis()) {
                throw new RevocationOperationException(503);
            }
        } catch (RevocationOperationException e) {
            r.setStatus(e.status());
            r.setContentType("application/json");
            r.setHeader("Cache-Control", "no-store");
            json.writeValue(r.getOutputStream(), ApiResponse.error(e.status(), e.getMessage()));
            return;
        }
        chain.doFilter(q, r);
    }
}
