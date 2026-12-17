package com.bf.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bf.auth.dto.request.Enable2FaRequest;
import com.bf.auth.dto.request.PlatformLoginRequest;
import com.bf.auth.dto.request.Setup2FaRequest;
import com.bf.auth.dto.request.Verify2FaRequest;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.repository.PlatformAuditLogRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.service.impl.PlatformAuthServiceImpl;
import com.bf.auth.service.impl.TotpServiceImpl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

@ExtendWith(MockitoExtension.class)
class PlatformAuthServiceTest {
    @Mock UserRepository users;
    @Mock PasswordEncoder passwords;
    @Mock TotpService totp;
    @Mock JwtTokenService tokens;
    @Mock PlatformAuditLogRepository audit;
    @Mock AuthIdentityTransactions transactions;
    @Mock IdentityChallengeStore store;
    @Mock MfaSecretProtection protection;
    final IdentityProofs proofs = new IdentityProofs();
    PlatformAuthServiceImpl service;
    User admin;
    String password, secret, proof, purpose;
    UUID episode;
    Instant now, deadline, consumed;
    IdentityChallengeStore.Bootstrap bootstrap;

    @BeforeEach
    void setup() {
        now = Instant.now();
        deadline = now.plusSeconds(300);
        episode = UUID.randomUUID();
        password = proofs.issue();
        secret = new TotpServiceImpl().generateSecret();
        proof = proofs.issue();
        purpose = "MFA_VERIFY";
        admin =
                User.builder()
                        .id(UUID.randomUUID())
                        .username("admin")
                        .email("admin@example.invalid")
                        .fullName("QA Admin")
                        .passwordHash("fixture-hash")
                        .roleCode("SUPER_ADMIN")
                        .status(UserStatus.ACTIVE)
                        .twoFactorEnabled(true)
                        .twoFactorSecret(secret)
                        .build();
        service =
                new PlatformAuthServiceImpl(
                        org.mockito.Mockito.mock(AuthSqlScope.class),
                        users,
                        passwords,
                        totp,
                        tokens,
                        audit,
                        transactions,
                        store,
                        proofs,
                        protection);
        lenient()
                .when(transactions.required(any()))
                .thenAnswer(call -> ((Supplier<?>) call.getArgument(0)).get());
        lenient()
                .when(users.lockPlatformAccountByEmail("admin@example.invalid"))
                .thenReturn(Optional.of(admin));
        lenient().when(users.lockById(admin.getId())).thenReturn(Optional.of(admin));
        lenient().when(passwords.matches(password, "fixture-hash")).thenReturn(true);
        lenient().when(store.now()).thenReturn(now);
        lenient()
                .when(store.episode(any(), anyBoolean()))
                .thenReturn(new IdentityChallengeStore.Episode(episode, deadline, 0));
        lenient().when(store.bootstrap(any(), anyLong())).thenAnswer(call -> bootstrap);
        lenient().when(store.bootstrapValid(any(), any(), anyLong())).thenReturn(true);
        lenient()
                .when(store.mfa(any(), anyBoolean()))
                .thenAnswer(
                        call ->
                                new IdentityChallengeStore.MfaChallenge(
                                        proofs.hash(proof),
                                        admin.getId(),
                                        purpose,
                                        0,
                                        episode,
                                        bootstrap == null ? null : bootstrap.id(),
                                        deadline,
                                        consumed,
                                        0,
                                        purpose.equals("MFA_INITIAL_ENROLL")
                                                ? "fixture-ciphertext"
                                                : null));
    }

    @Test
    void existingFactorLoginIssuesOnlyVerifyPurpose() {
        var response =
                service.login(
                        new PlatformLoginRequest("admin@example.invalid", password),
                        "loopback",
                        "QA");
        assertThat(response.mfaRequired()).isTrue();
        assertThat(response.setupRequired()).isFalse();
        assertThat(response.tempToken()).hasSize(43);
        verify(store)
                .issueMfa(
                        proofs.hash(response.tempToken()),
                        admin.getId(),
                        "MFA_VERIFY",
                        0,
                        new IdentityChallengeStore.Episode(episode, deadline, 0),
                        null);
        verify(users, never()).lockPlatformAccountByUsername(any());
    }

    @Test
    void usernameOnlyLookupIsUsedOnlyWhenEmailIsAbsent() {
        when(users.lockPlatformAccountByUsername("admin")).thenReturn(Optional.of(admin));
        var response = service.login(new PlatformLoginRequest("admin", password), "loopback", "QA");
        assertThat(response.setupRequired()).isFalse();
        verify(users).lockPlatformAccountByEmail("admin");
        verify(users).lockPlatformAccountByUsername("admin");
    }

    @Test
    void selectedAccountIdentifierIsRevalidatedUnderItsLock() {
        admin.setEmail("changed@example.invalid");
        assertThatThrownBy(
                        () ->
                                service.login(
                                        new PlatformLoginRequest("admin@example.invalid", password),
                                        "loopback",
                                        "QA"))
                .isInstanceOfSatisfying(
                        IdentityOperationException.class,
                        e -> assertThat(e.status()).isEqualTo(401));
        verify(store, never()).issueMfa(any(), any(), any(), anyLong(), any(), any());
    }

    @Test
    void pendingRetryRechecksChallengeAfterBootstrapLockWait() {
        initialEnrollment();
        when(store.now()).thenAnswer(call -> now);
        when(store.bootstrapValid(any(), any(), anyLong()))
                .thenAnswer(
                        call -> {
                            now = deadline.plusSeconds(1);
                            return true;
                        });
        assertThatThrownBy(() -> service.setup2Fa(new Setup2FaRequest(proof)))
                .isInstanceOfSatisfying(
                        IdentityOperationException.class,
                        e -> assertThat(e.status()).isEqualTo(401));
        verify(protection, never()).decrypt(any(), any(), any());
    }

    @Test
    void pendingRetryRechecksEpisodeAfterBootstrapLockWait() {
        initialEnrollment();
        Instant episodeDeadline = now.plusSeconds(5);
        when(store.episode(any(), anyBoolean()))
                .thenReturn(new IdentityChallengeStore.Episode(episode, episodeDeadline, 0));
        when(store.now()).thenAnswer(call -> now);
        when(store.bootstrapValid(any(), any(), anyLong()))
                .thenAnswer(
                        call -> {
                            now = episodeDeadline.plusSeconds(1);
                            return true;
                        });
        assertThatThrownBy(() -> service.setup2Fa(new Setup2FaRequest(proof)))
                .isInstanceOfSatisfying(
                        IdentityOperationException.class,
                        e -> assertThat(e.status()).isEqualTo(401));
        verify(protection, never()).decrypt(any(), any(), any());
    }

    @Test
    void pendingRetryDoesNotReturnSensitiveDataIfKeyReadCrossesDeadline() {
        initialEnrollment();
        when(store.now()).thenAnswer(call -> now);
        when(protection.decrypt(any(), any(), any()))
                .thenAnswer(
                        call -> {
                            now = deadline.plusSeconds(1);
                            return secret;
                        });
        assertThatThrownBy(() -> service.setup2Fa(new Setup2FaRequest(proof)))
                .isInstanceOfSatisfying(
                        IdentityOperationException.class,
                        e -> assertThat(e.status()).isEqualTo(401));
    }

    private void initialEnrollment() {
        admin.setTwoFactorEnabled(false);
        admin.setTwoFactorSecret(null);
        purpose = "MFA_INITIAL_ENROLL";
        bootstrap = new IdentityChallengeStore.Bootstrap(UUID.randomUUID(), 0, deadline);
    }

    @Test
    void loginDoesNotReturnProofWhenIssuanceWaitCrossesEpisodeDeadline() {
        when(store.now()).thenAnswer(call -> now);
        doAnswer(
                        call -> {
                            now = deadline.plusSeconds(1);
                            return null;
                        })
                .when(store)
                .issueMfa(any(), any(), any(), anyLong(), any(), any());
        assertThatThrownBy(
                        () ->
                                service.login(
                                        new PlatformLoginRequest("admin@example.invalid", password),
                                        "loopback",
                                        "QA"))
                .isInstanceOfSatisfying(
                        IdentityOperationException.class,
                        e -> assertThat(e.status()).isEqualTo(401));
    }

    @Test
    void verifyDoesNotReturnJwtWhenRequiredAuditWaitCrossesDeadline() {
        when(store.now()).thenAnswer(call -> now);
        when(totp.verifyCode(secret, "123456")).thenReturn(true);
        when(tokens.generatePlatformAdminToken(admin)).thenReturn(proofs.issue());
        when(audit.saveAndFlush(any()))
                .thenAnswer(
                        call -> {
                            now = deadline.plusSeconds(1);
                            return call.getArgument(0);
                        });
        assertThatThrownBy(
                        () ->
                                service.verify2Fa(
                                        new Verify2FaRequest(proof, "123456"), "loopback", "QA"))
                .isInstanceOfSatisfying(
                        IdentityOperationException.class,
                        e -> assertThat(e.status()).isEqualTo(401));
    }

    @Test
    void factorlessAccountWithoutExplicitBootstrapCannotEnroll() {
        admin.setTwoFactorEnabled(false);
        admin.setTwoFactorSecret(null);
        assertThatThrownBy(
                        () ->
                                service.login(
                                        new PlatformLoginRequest("admin@example.invalid", password),
                                        "loopback",
                                        "QA"))
                .isInstanceOfSatisfying(
                        IdentityOperationException.class,
                        e -> assertThat(e.status()).isEqualTo(403));
        verify(store, never()).issueMfa(any(), any(), any(), anyLong(), any(), any());
    }

    @Test
    void explicitBootstrapAllowsOnlyInitialEnrollment() {
        admin.setTwoFactorEnabled(false);
        admin.setTwoFactorSecret(null);
        bootstrap = new IdentityChallengeStore.Bootstrap(UUID.randomUUID(), 0, deadline);
        var response =
                service.login(
                        new PlatformLoginRequest("admin@example.invalid", password),
                        "loopback",
                        "QA");
        assertThat(response.setupRequired()).isTrue();
        verify(store)
                .issueMfa(
                        proofs.hash(response.tempToken()),
                        admin.getId(),
                        "MFA_INITIAL_ENROLL",
                        0,
                        new IdentityChallengeStore.Episode(episode, deadline, 0),
                        bootstrap);
    }

    @Test
    void enabledAccountCannotEnrollUsingOnlyPasswordStageChallenge() {
        assertThatThrownBy(() -> service.setup2Fa(new Setup2FaRequest(proof)))
                .isInstanceOfSatisfying(
                        IdentityOperationException.class,
                        e -> assertThat(e.status()).isEqualTo(403));
        assertThatThrownBy(
                        () ->
                                service.enable2Fa(
                                        new Enable2FaRequest(proof, "123456"), "loopback", "QA"))
                .isInstanceOf(IdentityOperationException.class);
        verify(totp, never()).generateSecret();
        verify(tokens, never()).generatePlatformAdminToken(any());
        verify(users, never()).saveAndFlush(any());
    }

    @Test
    void validExistingFactorIssuesTokenAndAuditOnce() {
        when(totp.verifyCode(secret, "123456")).thenReturn(true);
        String jwt = proofs.issue();
        when(tokens.generatePlatformAdminToken(admin)).thenReturn(jwt);
        when(tokens.getExpirationSeconds()).thenReturn(300L);
        var response = service.verify2Fa(new Verify2FaRequest(proof, "123456"), "loopback", "QA");
        assertThat(response.accessToken()).isEqualTo(jwt);
        assertThat(response.profile().role()).isEqualTo("SUPER_ADMIN");
        assertThat(response.toString()).doesNotContain(jwt);
        verify(store).consumeMfa(any());
        verify(audit).saveAndFlush(any());
    }

    @Test
    void failedAttemptIsReturnedFromTransactionBeforeHttpError() {
        when(store.failed(any())).thenReturn(5);
        assertThatThrownBy(
                        () ->
                                service.verify2Fa(
                                        new Verify2FaRequest(proof, "123456"), "loopback", "QA"))
                .isInstanceOfSatisfying(
                        IdentityOperationException.class,
                        e -> assertThat(e.status()).isEqualTo(429));
        verify(store).failed(any());
        verify(tokens, never()).generatePlatformAdminToken(any());
    }

    @Test
    void expiredReusedLockedAndRoleChangedChallengesNeverIssueJwt() {
        deadline = now.minusSeconds(1);
        assertThatThrownBy(
                        () ->
                                service.verify2Fa(
                                        new Verify2FaRequest(proof, "123456"), "loopback", "QA"))
                .isInstanceOf(IdentityOperationException.class);
        deadline = now.plusSeconds(300);
        consumed = now;
        assertThatThrownBy(
                        () ->
                                service.verify2Fa(
                                        new Verify2FaRequest(proof, "123456"), "loopback", "QA"))
                .isInstanceOf(IdentityOperationException.class);
        consumed = null;
        admin.setStatus(UserStatus.LOCKED);
        assertThatThrownBy(
                        () ->
                                service.verify2Fa(
                                        new Verify2FaRequest(proof, "123456"), "loopback", "QA"))
                .isInstanceOf(IdentityOperationException.class);
        admin.setStatus(UserStatus.ACTIVE);
        admin.setRoleCode("OWNER");
        assertThatThrownBy(
                        () ->
                                service.verify2Fa(
                                        new Verify2FaRequest(proof, "123456"), "loopback", "QA"))
                .isInstanceOf(IdentityOperationException.class);
        verify(tokens, never()).generatePlatformAdminToken(any());
    }

    @Test
    void inconsistentEnabledAccountCannotBecomeBootstrap() {
        admin.setTwoFactorSecret(null);
        assertThatThrownBy(
                        () ->
                                service.login(
                                        new PlatformLoginRequest("admin@example.invalid", password),
                                        "loopback",
                                        "QA"))
                .isInstanceOfSatisfying(
                        IdentityOperationException.class,
                        e -> assertThat(e.reason()).isEqualTo("MFA_STATE_INCONSISTENT"));
    }

    @Test
    void wrongPasswordNeverStartsAnEpisode() {
        assertThatThrownBy(
                        () ->
                                service.login(
                                        new PlatformLoginRequest(
                                                "admin@example.invalid", "incorrect"),
                                        "loopback",
                                        "QA"))
                .isInstanceOf(IdentityOperationException.class);
        verify(store, never()).episode(any(), anyBoolean());
    }
}
