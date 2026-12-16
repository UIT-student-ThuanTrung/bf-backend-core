package com.bf.auth.service;

import com.bf.auth.config.JwtProperties;
import com.bf.auth.config.RsaKeyProvider;
import com.bf.auth.exception.RevocationOperationException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.ParseException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

@Service
public class AccessVerificationService {
    private static final PathPattern PLATFORM =
            PathPatternParser.defaultInstance.parse("/api/v1/platform/**");
    private static final PathPattern PLATFORM_TENANT =
            PathPatternParser.defaultInstance.parse("/api/v1/platform/tenants/{tenant}");
    private static final PathPattern RECIPES =
            PathPatternParser.defaultInstance.parse("/api/v1/recipes/**");

    public record Credential(
            UUID user,
            UUID tenant,
            UUID session,
            String key,
            Instant expiry,
            long revision,
            Long tenantRevision,
            boolean support) {}

    public record Decision(String credentialDigest, String contextDigest, long validForMillis) {}

    private final AccessRevocationStore store;
    private final RsaKeyProvider keys;
    private final JwtProperties properties;
    private final TransactionTemplate reads;
    private final Semaphore capacity = new Semaphore(16);

    public AccessVerificationService(
            AccessRevocationStore store,
            RsaKeyProvider keys,
            @Qualifier("jwtProperties") JwtProperties properties,
            PlatformTransactionManager manager) {
        this.store = store;
        this.keys = keys;
        this.properties = properties;
        reads = new TransactionTemplate(manager);
        reads.setReadOnly(true);
    }

    public Credential credential(String token) {
        try {
            if (token == null || token.isBlank() || token.length() > 16384) {
                throw new RevocationOperationException(401);
            }
            SignedJWT jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm())
                    || !jwt.verify(new RSASSAVerifier(keys.getPublicKey()))) {
                throw new RevocationOperationException(401);
            }
            JWTClaimsSet c = jwt.getJWTClaimsSet();
            if (!properties.getIssuer().equals(c.getIssuer())
                    || !Long.valueOf(1).equals(c.getLongClaim("access_version"))
                    || c.getExpirationTime() == null
                    || c.getIssueTime() == null
                    || c.getJWTID() == null
                    || c.getJWTID().isBlank()) {
                throw new RevocationOperationException(401);
            }
            UUID user = uuid(c.getSubject());
            UUID tenant =
                    c.getClaim("tenant_id") == null ? null : uuid(c.getStringClaim("tenant_id"));
            boolean support = Boolean.TRUE.equals(c.getBooleanClaim("is_support_access"));
            if (tenant == null
                    && (support
                            || !Boolean.TRUE.equals(c.getBooleanClaim("is_platform_admin"))
                            || !"SUPER_ADMIN".equals(c.getStringClaim("role")))) {
                throw new RevocationOperationException(401);
            }
            Long revision = c.getLongClaim("security_revision"),
                    tenantRevision = c.getLongClaim("tenant_revision");
            if (revision == null
                    || revision < 0
                    || (tenant != null && (tenantRevision == null || tenantRevision < 0))) {
                throw new RevocationOperationException(401);
            }
            String profile = c.getStringClaim("access_profile");
            if (!support
                    && (Boolean.TRUE.equals(c.getBooleanClaim("is_platform_admin"))
                            ? !("ADMIN".equals(profile)
                                    && tenant == null
                                    && "SUPER_ADMIN".equals(c.getStringClaim("role")))
                            : !("STAFF".equals(profile)
                                    && tenant != null
                                    && !"SUPER_ADMIN".equals(c.getStringClaim("role"))))) {
                throw new RevocationOperationException(401);
            }
            UUID session = support ? uuid(c.getStringClaim("support_session_id")) : null;
            if (!support && c.getClaim("support_session_id") != null) {
                throw new RevocationOperationException(401);
            }
            if (support
                    && (!"SUPPORT".equals(c.getStringClaim("access_profile"))
                            || !"SUPER_ADMIN".equals(c.getStringClaim("role")))) {
                throw new RevocationOperationException(401);
            }
            return new Credential(
                    user,
                    tenant,
                    session,
                    digest(c.getIssuer() + "\n" + c.getJWTID()),
                    c.getExpirationTime().toInstant(),
                    revision,
                    tenantRevision,
                    support);
        } catch (RevocationOperationException e) {
            throw e;
        } catch (Exception e) {
            throw new RevocationOperationException(401);
        }
    }

    public Decision verify(String token, String method, String path, String profile) {
        long started = System.nanoTime();
        if (!capacity.tryAcquire()) {
            throw new RevocationOperationException(503);
        }
        try {
            Credential c = credential(token);
            if (profile == null
                    || !Set.of("AUTH", "GATEWAY", "RECIPE", "TABLE").contains(profile)
                    || method == null
                    || path == null
                    || !path.startsWith("/")) {
                throw new RevocationOperationException(403);
            }
            // Match MVC path segments, but bind the decision digest to the exact caller-supplied
            // path.
            PathContainer route = PathContainer.parsePath(path);
            final JWTClaimsSet claims;
            final String requiredRole;
            try {
                claims = SignedJWT.parse(token).getJWTClaimsSet();
                requiredRole = claims.getStringClaim("role");
            } catch (ParseException invalid) {
                throw new RevocationOperationException(401);
            }
            Decision decision =
                    reads.execute(
                            tx -> {
                                store.boundNetworkDeadline(started, 750);
                                var state =
                                        store.state(
                                                c.user(),
                                                c.tenant(),
                                                c.session(),
                                                c.key(),
                                                requiredRole,
                                                c.support() || c.tenant() == null);
                                if (!c.expiry().isAfter(state.now())) {
                                    throw new RevocationOperationException(401);
                                }
                                if (state.userRevision() == null
                                        || (c.tenant() != null && state.tenantRevision() == null)) {
                                    throw new RevocationOperationException(503);
                                }
                                if (state.revoked()
                                        || !state.rolePermitted()
                                        || c.revision() != state.userRevision()
                                        || (c.tenant() != null
                                                && !c.tenantRevision()
                                                        .equals(state.tenantRevision()))) {
                                    throw new RevocationOperationException(401);
                                }
                                if (!"ACTIVE".equals(state.userStatus())
                                        || (c.tenant() != null
                                                && !"ACTIVE".equals(state.tenantStatus()))) {
                                    throw new RevocationOperationException(403);
                                }
                                try {
                                    if (claims.getNotBeforeTime() != null
                                            && claims.getNotBeforeTime()
                                                    .toInstant()
                                                    .isAfter(state.now())) {
                                        throw new RevocationOperationException(401);
                                    }
                                    if (claims.getIssueTime()
                                            .toInstant()
                                            .isAfter(state.now().plusSeconds(1))) {
                                        throw new RevocationOperationException(401);
                                    }
                                    if ("TABLE".equals(profile)
                                            && (c.support()
                                                    || Boolean.TRUE.equals(
                                                            claims.getBooleanClaim(
                                                                    "is_platform_admin"))
                                                    || claims.getAudience() == null
                                                    || !claims.getAudience()
                                                            .contains(
                                                                    properties
                                                                            .getTableWebsocketAudience()))) {
                                        throw new RevocationOperationException(403);
                                    }
                                } catch (ParseException invalid) {
                                    throw new RevocationOperationException(401);
                                }
                                if (!c.support() && c.tenant() != null) {
                                    for (var permission : RolePermission.values()) {
                                        if (permission.applies(requiredRole, method, route)
                                                && !store.allowed(c.tenant(), requiredRole, permission)) {
                                            throw new RevocationOperationException(403);
                                        }
                                    }
                                    try {
                                        String branch = claims.getStringClaim("branch_id");
                                        store.verifyPosBinding(
                                                c.key(),
                                                c.user(),
                                                c.tenant(),
                                                branch == null ? null : uuid(branch));
                                    } catch (ParseException invalid) {
                                        throw new RevocationOperationException(401);
                                    }
                                }
                                Instant deadline = c.expiry();
                                if (c.support()) {
                                    if (!c.user().equals(state.sessionAdmin())
                                            || !c.tenant().equals(state.sessionTenant())
                                            || state.sessionExpiry() == null
                                            || state.sessionRevoked() != null
                                            || !state.sessionExpiry().isAfter(state.now())
                                            || deadline.isAfter(state.sessionExpiry())) {
                                        throw new RevocationOperationException(401);
                                    }
                                    if ("TABLE".equals(profile)) {
                                        throw new RevocationOperationException(403);
                                    }
                                    if (PLATFORM.matches(route)) {
                                        var match = PLATFORM_TENANT.matchAndExtract(route);
                                        if (!"GET".equals(method)
                                                || match == null
                                                || !c.tenant()
                                                        .equals(
                                                                uuid(
                                                                        match.getUriVariables()
                                                                                .get("tenant")))) {
                                            throw new RevocationOperationException(403);
                                        }
                                    }
                                }
                                if ("RECIPE".equals(profile)
                                        && (c.tenant() == null || !RECIPES.matches(route))) {
                                    throw new RevocationOperationException(403);
                                }
                                long elapsed =
                                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                                long valid =
                                        Math.min(
                                                1000 - elapsed,
                                                deadline.toEpochMilli()
                                                        - state.now().toEpochMilli()
                                                        - elapsed);
                                if (elapsed >= 750 || valid <= 0) {
                                    throw new RevocationOperationException(503);
                                }
                                store.boundNetworkDeadline(started, 750);
                                return new Decision(
                                        digest(token),
                                        digest(method + "\n" + path + "\n" + profile),
                                        valid);
                            });
            if (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) >= 750) {
                throw new RevocationOperationException(503);
            }
            return decision;
        } catch (RevocationOperationException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new RevocationOperationException(503);
        } finally {
            capacity.release();
        }
    }

    public static String digest(String text) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    private static UUID uuid(String value) {
        if (value == null || !value.matches("[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")) {
            throw new RevocationOperationException(401);
        }
        return UUID.fromString(value);
    }
}
