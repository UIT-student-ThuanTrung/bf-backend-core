package com.bf.auth.config;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.InternalAuthFilter;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class RsaJwtDirectAuthenticatorTest {
    private static final Tokens TOKENS = new Tokens();
    private RsaJwtDirectAuthenticator authenticator;
    private JwtProperties properties;

    @BeforeEach
    void setup() throws Exception {
        RsaKeyProvider keys = mock(RsaKeyProvider.class);
        when(keys.getPublicKey()).thenReturn(TOKENS.key.toRSAPublicKey());
        properties = new JwtProperties();
        authenticator = new RsaJwtDirectAuthenticator(keys, properties);
    }

    @AfterEach
    void cleanup() {
        TenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    private void assertDenied(String token) {
        assertThat(authenticator.authenticate(token)).isFalse();
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(TenantContextHolder.getBranchId()).isNull();
        assertThat(TenantContextHolder.isSystemScope()).isFalse();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void signedTenantCannotBeOverriddenByHeaderContext() throws Exception {
        TenantContextHolder.setTenantId(UUID.randomUUID());
        assertDenied(TOKENS.token(builder -> { }));
    }

    @Test
    void verifiedIdentityBindsBothScopesAndSignalsCallerCleanup() throws Exception {
        TenantContextHolder.setTenantId(TOKENS.tenant);
        TenantContextHolder.setBranchId(TOKENS.branch);
        assertThat(authenticator.authenticate(TOKENS.token(builder -> { }))).isTrue();
        assertThat(TenantContextHolder.getTenantId()).isEqualTo(TOKENS.tenant);
        assertThat(TenantContextHolder.getBranchId()).isEqualTo(TOKENS.branch);
        assertThat(SecurityContextHolder.getContext().getAuthentication().getName()).isEqualTo(TOKENS.user.toString());
    }

    @Test
    void conflictingBranchAndUnsignedBranchSelectionAreDenied() throws Exception {
        TenantContextHolder.setBranchId(UUID.randomUUID());
        assertDenied(TOKENS.token(builder -> { }));
        TenantContextHolder.setBranchId(TOKENS.branch);
        assertDenied(TOKENS.token(builder -> builder.claim("branch_id", null)));
    }

    @Test
    void branchlessStaffDoesNotAcquireBranchAuthority() throws Exception {
        assertThat(authenticator.authenticate(TOKENS.token(builder -> builder.claim("branch_id", null)))).isTrue();
        assertThat(TenantContextHolder.getTenantId()).isEqualTo(TOKENS.tenant);
        assertThat(TenantContextHolder.getBranchId()).isNull();
    }

    @Test
    void malformedScopeAndMissingStaffTenantNeverPublishAPrincipal() throws Exception {
        List<Consumer<JWTClaimsSet.Builder>> changes = List.of(
                b -> b.subject(null), b -> b.subject("bad-user"), b -> b.claim("tenant_id", null),
                b -> b.claim("tenant_id", "bad-tenant"), b -> b.claim("branch_id", "bad-branch"),
                b -> b.claim("branch_id", 12), b -> b.claim("role", null));
        for (Consumer<JWTClaimsSet.Builder> change : changes) {
            assertDenied(TOKENS.token(change));
        }
    }

    @Test
    void invalidSignatureAndLifetimeClearAllCandidateState() throws Exception {
        RSAKey wrong = new RSAKeyGenerator(2048).generate();
        for (String token : List.of(TOKENS.token(b -> { }, wrong), "malformed-token",
                TOKENS.token(b -> b.expirationTime(Date.from(Instant.now().minusSeconds(1)))),
                TOKENS.token(b -> b.expirationTime(null)),
                TOKENS.token(b -> b.notBeforeTime(Date.from(Instant.now().plusSeconds(120)))),
                TOKENS.token(b -> b.issuer("wrong-issuer")))) {
            TenantContextHolder.setTenantId(TOKENS.tenant);
            TenantContextHolder.setBranchId(TOKENS.branch);
            TenantContextHolder.setSystemScope(true);
            InternalAuthFilter.setAuthenticationContext("stale-user", "OWNER");
            assertDenied(token);
        }
    }

    @Test
    void platformAndSupportKeepDistinctScopeContracts() throws Exception {
        assertThat(authenticator.authenticate(TOKENS.token(b -> b.claim("tenant_id", null)
                .claim("branch_id", null).claim("role", "SUPER_ADMIN").claim("is_platform_admin", true)))).isFalse();
        assertThat(SecurityContextHolder.getContext().getAuthentication().getName()).isEqualTo(TOKENS.user.toString());
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(authenticator.authenticate(TOKENS.token(b -> b.claim("branch_id", null)
                .claim("role", "SUPER_ADMIN").claim("is_platform_admin", true).claim("is_support_access", true)))).isTrue();
        assertThat(TenantContextHolder.getTenantId()).isEqualTo(TOKENS.tenant);
    }

    @Test
    void missingTenantCannotMasqueradeAsPlatformViaRoleAlone() throws Exception {
        assertDenied(TOKENS.token(b -> b.claim("tenant_id", null).claim("branch_id", null)
                .claim("role", "SUPER_ADMIN")));
    }

    @Test
    void configuredIssuerIsUsedWithoutRequiringWebSocketAudience() throws Exception {
        properties.setIssuer("configured-auth-issuer");
        assertDenied(TOKENS.token(b -> { }));
        assertThat(authenticator.authenticate(TOKENS.token(b -> b.issuer("configured-auth-issuer")))).isTrue();
    }

    @Test
    void globalPlatformTokenCannotAcquireTenantFromAHeader() throws Exception {
        TenantContextHolder.setTenantId(TOKENS.tenant);
        assertDenied(TOKENS.token(b -> b.claim("tenant_id", null).claim("branch_id", null)
                .claim("role", "SUPER_ADMIN").claim("is_platform_admin", true)));
    }

    /** In-memory test issuer. Only ephemeral generated keys, never production key material. */
    public static final class Tokens {
        public final UUID user = UUID.randomUUID();
        public final UUID tenant = UUID.randomUUID();
        public final UUID branch = UUID.randomUUID();
        public final RSAKey key;

        public Tokens() {
            try {
                key = new RSAKeyGenerator(2048).keyID("test-direct").generate();
            } catch (Exception failure) {
                throw new IllegalStateException("Cannot generate test signing key", failure);
            }
        }

        public String token(Consumer<JWTClaimsSet.Builder> change) throws Exception {
            return token(change, key);
        }

        public String token(Consumer<JWTClaimsSet.Builder> change, RSAKey signingKey) throws Exception {
            Instant now = Instant.now();
            JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().issuer("bf-auth-service").subject(user.toString())
                    .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(300)))
                    .claim("role", "OWNER").claim("tenant_id", tenant.toString()).claim("branch_id", branch.toString());
            change.accept(claims);
            SignedJWT token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test-direct")
                    .type(JOSEObjectType.JWT).build(), claims.build());
            token.sign(new RSASSASigner(signingKey));
            return token.serialize();
        }
    }
}
