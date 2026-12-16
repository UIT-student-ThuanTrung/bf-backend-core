package com.bf.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bf.auth.config.AccessRevocationFilter;
import com.bf.auth.config.AccessRevocationFilter.OwnerAdmission;
import com.bf.auth.entity.User;
import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.exception.RevocationOperationException;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.service.impl.JwtTokenServiceImpl;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class OwnerMfaServiceTest {
    private final UUID actor = UUID.randomUUID();
    private final User owner = User.builder().id(actor).roleCode("OWNER").build();
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final IdentityChallengeStore identities = mock(IdentityChallengeStore.class);
    private final OwnerMfaService service = new OwnerMfaService(
            jdbc, mock(UserRepository.class), new IdentityProofs(), identities,
            mock(MfaSecretProtection.class), mock(TotpService.class), mock(PasswordEncoder.class),
            mock(TokenRevocationService.class), mock(PlatformTransactionManager.class), false);

    @Test
    void unenrolledOwnerKeepsLegacyLogin() {
        assertThat(service.challengeFor(owner, null, false)).isNull();
    }

    @Test
    void legacyLoginCannotStartOrBypassAnEnrolledAccount() {
        when(identities.factor(actor)).thenReturn("protected");
        assertThatThrownBy(() -> service.challengeFor(owner, null, false))
                .isInstanceOfSatisfying(IdentityOperationException.class,
                        error -> assertThat(error.reason()).isEqualTo("OWNER_MFA_CLIENT_REQUIRED"));
    }

    @Test
    void passwordAloneCannotAuthorizeNewFactorAfterRecovery() {
        when(jdbc.queryForObject(
                "select exists(select 1 from auth_owner_mfa_reenrollment where user_id=?)",
                Boolean.class, actor)).thenReturn(true);
        Instant expiry = Instant.now().plusSeconds(300);
        when(identities.episode(actor, true))
                .thenReturn(new IdentityChallengeStore.Episode(UUID.randomUUID(), expiry, 0));

        var result = service.challengeFor(owner, null, true);

        assertThat(result.status()).isEqualTo("MFA_REQUIRED");
        assertThat(result.expiresAt()).isEqualTo(expiry);
        verify(jdbc).update(any(String.class), eq(actor), any(String.class), eq("VERIFY"), eq(0L),
                any(), eq(null), eq(null));
    }

    @Test
    void firstEnrollmentStartsDisabledForCoordinatedRollout() {
        assertThatThrownBy(() -> service.enroll(actor, "reauth"))
                .isInstanceOfSatisfying(IdentityOperationException.class,
                        error -> assertThat(error.reason()).isEqualTo("OWNER_MFA_ENROLLMENT_UNAVAILABLE"));
    }

    @Test
    void ownerTokenAdmittedBeforeRevocationCannotMintWithNewRevision() {
        UUID tenant = UUID.randomUUID();
        var accessStore = mock(AccessRevocationStore.class);
        when(accessStore.issuance(actor, tenant))
                .thenReturn(new AccessRevocationStore.Snapshot(Instant.now(), 8L, 1L));
        JwtTokenService issuer = new JwtTokenServiceImpl(accessStore, null, null, null, null);
        var request = new MockHttpServletRequest();
        request.setAttribute(AccessRevocationFilter.OWNER_ADMISSION_ATTRIBUTE,
                new OwnerAdmission(actor.toString(), 7L));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            assertThatThrownBy(() -> issuer.generateStaffToken(owner, tenant, 900L))
                    .isInstanceOfSatisfying(RevocationOperationException.class,
                            error -> assertThat(error.status()).isEqualTo(401));
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }
}
