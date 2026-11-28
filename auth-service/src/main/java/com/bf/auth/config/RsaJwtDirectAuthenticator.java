package com.bf.auth.config;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.InternalAuthFilter;
import com.bf.common.security.JwtDirectAuthenticator;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.text.ParseException;
import java.util.Date;
import java.util.UUID;

/**
 * Triển khai JwtDirectAuthenticator cho auth-service sử dụng RSA Public Key để verify token.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RsaJwtDirectAuthenticator implements JwtDirectAuthenticator {

    private final RsaKeyProvider rsaKeyProvider;
    private final JwtProperties jwtProperties;

    @Override
    public boolean authenticate(String token) {
        // Header-derived context is only a candidate to compare, never fallback authority.
        UUID candidateTenant = TenantContextHolder.getTenantId();
        UUID candidateBranch = TenantContextHolder.getBranchId();
        TenantContextHolder.clear();
        SecurityContextHolder.clearContext();
        try {
            if (token == null || token.isBlank()) {
                return false;
            }
            SignedJWT signedJWT = SignedJWT.parse(token);
            JWSVerifier verifier = new RSASSAVerifier(rsaKeyProvider.getPublicKey());
            if (!JWSAlgorithm.RS256.equals(signedJWT.getHeader().getAlgorithm()) || !signedJWT.verify(verifier)) {
                return false;
            }

            JWTClaimsSet claims = signedJWT.getJWTClaimsSet();
            Date now = new Date();
            Date expirationTime = claims.getExpirationTime();
            Date notBefore = claims.getNotBeforeTime();
            String issuer = jwtProperties.getIssuer();
            if (issuer == null || issuer.isBlank() || !issuer.equals(claims.getIssuer())
                    || expirationTime == null || !expirationTime.after(now)
                    || (notBefore != null && notBefore.after(now))) {
                return false;
            }

            UUID userId = requiredUuid(claims.getClaim("sub"));
            String role = claims.getStringClaim("role");
            UUID tenantId = optionalUuid(claims.getClaim("tenant_id"));
            UUID branchId = optionalUuid(claims.getClaim("branch_id"));
            boolean globalPlatform = Boolean.TRUE.equals(claims.getBooleanClaim("is_platform_admin"))
                    && !Boolean.TRUE.equals(claims.getBooleanClaim("is_support_access"))
                    && "SUPER_ADMIN".equals(role);
            if (role == null || role.isBlank() || (tenantId == null && !globalPlatform)
                    || (tenantId == null && branchId != null)
                    || (candidateTenant != null && !candidateTenant.equals(tenantId))
                    || (candidateBranch != null && !candidateBranch.equals(branchId))) {
                return false;
            }

            // Publish only after the complete verified identity/scope has passed validation.
            if (tenantId != null) {
                TenantContextHolder.setTenantId(tenantId);
            }
            if (branchId != null) {
                TenantContextHolder.setBranchId(branchId);
            }
            InternalAuthFilter.setAuthenticationContext(userId.toString(), role);
            // InternalAuthFilter interprets this as tenant-scope cleanup, not authentication success.
            return tenantId != null;
        } catch (ParseException | JOSEException | IllegalArgumentException failure) {
            TenantContextHolder.clear();
            SecurityContextHolder.clearContext();
            log.warn("Direct JWT validation failed");
            return false;
        }
    }

    private static UUID optionalUuid(Object value) {
        return value == null ? null : requiredUuid(value);
    }

    private static UUID requiredUuid(Object value) {
        if (!(value instanceof String text)
                || !text.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
            throw new IllegalArgumentException("Invalid signed scope");
        }
        return UUID.fromString(text);
    }
}
