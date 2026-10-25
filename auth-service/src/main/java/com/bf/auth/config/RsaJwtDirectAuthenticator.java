package com.bf.auth.config;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.InternalAuthFilter;
import com.bf.common.security.JwtDirectAuthenticator;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.SignedJWT;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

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

    @Override
    public boolean authenticate(String token) {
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
                InternalAuthFilter.setAuthenticationContext(userId, role);
            }

            return setTenant;
        } catch (Exception e) {
            log.warn("Failed to parse or verify direct JWT: {}", e.getMessage());
            return false;
        }
    }
}
