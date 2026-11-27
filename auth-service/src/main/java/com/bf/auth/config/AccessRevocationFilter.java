package com.bf.auth.config;

import com.bf.auth.exception.RevocationOperationException;
import com.bf.auth.service.AccessVerificationService;
import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.security.core.context.SecurityContextHolder;
import java.util.Objects;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

@Component
public class AccessRevocationFilter extends OncePerRequestFilter {
    public static final String ADMISSION_STARTED = AccessRevocationFilter.class.getName() + ".started";

    /** Stamp before existing local JWT authentication; attributes are server-owned. */
    public static final class AdmissionStart extends OncePerRequestFilter {
        @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                FilterChain chain) throws IOException, ServletException {
            request.setAttribute(ADMISSION_STARTED, System.nanoTime());
            chain.doFilter(request, response);
        }
    }

    private final AccessVerificationService service;
    private final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    public AccessRevocationFilter(AccessVerificationService service) { this.service=service; }
    static boolean requiresVerification(String method,String p) {
        return !("OPTIONS".equals(method) || !p.startsWith("/api/") || p.startsWith("/api/v1/auth/registration/")
            || p.startsWith("/api/v1/platform/auth/") || p.equals("/api/v1/auth/login") || p.equals("/api/v1/auth/staffs/login")
            || p.equals("/api/v1/auth/tenants/resolve") || p.equals("/api/v1/auth/logout") || p.startsWith("/api/v1/auth/reset-password")
            || p.equals("/api/v1/auth/forgot-password") || p.contains("/.well-known/"));
    }
    @Override protected boolean shouldNotFilter(HttpServletRequest q) {
        return !requiresVerification(q.getMethod(),q.getRequestURI());
    }
    @Override protected void doFilterInternal(HttpServletRequest q,HttpServletResponse r,FilterChain chain) throws IOException,ServletException {
        String bearer=q.getHeader("Authorization");
        // Preserve the existing machine receipt lookup, never human management admission.
        if(bearer==null && "GET".equals(q.getMethod()) && q.getRequestURI().matches("/api/v1/auth/receipt-approvals/[a-fA-F0-9-]{36}")) {
            chain.doFilter(q,r);return;
        }
        try {
            if(bearer==null || !bearer.regionMatches(true,0,"Bearer ",0,7)) throw new RevocationOperationException(401);
            Object admission = q.getAttribute(ADMISSION_STARTED);
            if (!(admission instanceof Long started) || System.nanoTime() - started >= TimeUnit.SECONDS.toNanos(1))
                throw new RevocationOperationException(503);
            var decision=service.verify(bearer.substring(7).trim(),q.getMethod(),q.getRequestURI(),"AUTH");
            try {
                var claims=SignedJWT.parse(bearer.substring(7).trim()).getJWTClaimsSet();
                var authentication=SecurityContextHolder.getContext().getAuthentication();
                String signedRole=claims.getStringClaim("role");
                if(authentication==null || !authentication.getName().equals(claims.getSubject())
                    || authentication.getAuthorities().stream().noneMatch(a->a.getAuthority().equals("ROLE_"+signedRole)))
                    throw new RevocationOperationException(401);
                if(TenantContextHolder.getTenantId()!=null && !Objects.equals(TenantContextHolder.getTenantId().toString(),claims.getStringClaim("tenant_id")))
                    throw new RevocationOperationException(401);
                if(TenantContextHolder.getBranchId()!=null && !Objects.equals(TenantContextHolder.getBranchId().toString(),claims.getStringClaim("branch_id")))
                    throw new RevocationOperationException(401);
            } catch(RevocationOperationException e) { throw e; }
            catch(Exception malformed) { throw new RevocationOperationException(401); }
            long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started);
            if(decision==null || elapsed>=1000 || elapsed>=decision.validForMillis()) throw new RevocationOperationException(503);
        } catch(RevocationOperationException e) {
            r.setStatus(e.status());r.setContentType("application/json");r.setHeader("Cache-Control","no-store");
            json.writeValue(r.getOutputStream(),ApiResponse.error(e.status(),e.getMessage()));return;
        }
        chain.doFilter(q,r);
    }
}
