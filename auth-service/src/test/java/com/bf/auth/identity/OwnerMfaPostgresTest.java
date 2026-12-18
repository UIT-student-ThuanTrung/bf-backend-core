package com.bf.auth.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.service.AccessRevocationStore;
import com.bf.auth.service.IdentityChallengeStore;
import com.bf.auth.service.IdentityProofs;
import com.bf.auth.service.MfaSecretProtection;
import com.bf.auth.service.OwnerMfaService;
import com.bf.auth.service.TokenRevocationService;
import com.bf.auth.service.impl.TotpServiceImpl;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

@EnabledIfEnvironmentVariable(named = "AUTH_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/auth_identity_test")
class OwnerMfaPostgresTest {
    @TempDir
    Path keys;

    @Test
    void enrollmentVerificationAndBackupRecoveryPreserveAuthorizationAndRevokeSessions() throws Exception {
        try (var fixture = new IdentityFixture()) {
            var db = fixture.runtime;
            UUID actor = fixture.pending();
            fixture.transactions().executeWithoutResult(tx -> {
                db.queryForObject("select set_config('bf.auth_subject',?,true)", String.class, actor.toString());
                assertThat(db.update("update users set status='ACTIVE',role_code='OWNER' where id=?", actor))
                        .isEqualTo(1);
            });
            var passwords = new BCryptPasswordEncoder();
            User owner = User.builder().id(actor).email("owner@example.invalid").roleCode("OWNER")
                    .status(UserStatus.ACTIVE).passwordHash(passwords.encode("QA password")).build();
            UserRepository users = mock(UserRepository.class);
            when(users.lockById(actor)).thenAnswer(call -> {
                db.queryForObject("select id from users where id=? for update", UUID.class, actor);
                return Optional.of(owner);
            });
            var identities = new IdentityChallengeStore(db);
            var access = new AccessRevocationStore(db);
            TokenRevocationService revocations = mock(TokenRevocationService.class);
            doAnswer(call -> {
                access.revokeUser(call.getArgument(0));
                return null;
            }).when(revocations).revokeAllUserTokens(any());
            var totp = new TotpServiceImpl();
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            String key = Base64.getEncoder().encodeToString(bytes);
            Path keyset = keys.resolve("owner-qa-keys.json");
            Files.writeString(keyset, """
                    {"activeKeyId":"qa","keys":{"qa":"%s"}}
                    """.formatted(key));
            var service = new OwnerMfaService(db, users, new IdentityProofs(), identities,
                    new MfaSecretProtection(keyset.toString()), totp, passwords, revocations,
                    new DataSourceTransactionManager(db.getDataSource()), true);

            long oldRevision = access.issuance(actor, null).userRevision();
            assertThatThrownBy(() -> service.enroll(actor, "wrong password"))
                    .isInstanceOf(IdentityOperationException.class);
            var pending = service.enroll(actor, "QA password");
            assertThat(identities.factor(actor)).isNull();
            assertThatThrownBy(() -> service.confirm(actor, pending.enrollmentToken(), "wrong", false))
                    .isInstanceOf(IdentityOperationException.class);
            var backup = service.confirm(actor, pending.enrollmentToken(), code(totp, pending.secret()), false);
            assertThat(backup.backupCodes()).hasSize(8);
            assertThat(identities.factor(actor)).doesNotContain(pending.secret());
            long enrolledRevision = access.issuance(actor, null).userRevision();
            assertThat(enrolledRevision).isGreaterThan(oldRevision);
            assertThatThrownBy(() -> service.confirm(actor, pending.enrollmentToken(), "000000", false))
                    .isInstanceOf(IdentityOperationException.class);
            var login = fixture.transactions().execute(tx -> service.challengeFor(owner, null, true));
            UUID verified = service.verify(login.challengeToken(), code(totp, pending.secret()),
                    result -> result.user().getId());
            assertThat(verified).isEqualTo(actor);
            assertThatThrownBy(() -> service.verify(login.challengeToken(), "000000", result -> actor))
                    .isInstanceOf(IdentityOperationException.class);

            var password = fixture.transactions().execute(tx -> service.challengeFor(owner, null, true));
            var recovery = service.recover(password.challengeToken(), backup.backupCodes().getFirst());
            assertThat(recovery.status()).isEqualTo("MFA_REENROLL_REQUIRED");
            assertThat(identities.factor(actor)).isNull();
            assertThat(access.issuance(actor, null).userRevision()).isGreaterThan(enrolledRevision);
            assertThat(db.queryForList("select action from auth_owner_mfa_audit order by id", String.class))
                    .containsExactly("ENROLLED", "RECOVERED");

            var passwordAfterRecovery = fixture.transactions().execute(tx -> service.challengeFor(owner, null, true));
            assertThat(passwordAfterRecovery.status()).isEqualTo("MFA_REQUIRED");
            assertThatThrownBy(() -> service.reenroll(passwordAfterRecovery.challengeToken()))
                    .isInstanceOf(IdentityOperationException.class);
            assertThatThrownBy(
                    () -> service.recover(passwordAfterRecovery.challengeToken(), backup.backupCodes().getFirst()))
                    .isInstanceOf(IdentityOperationException.class);
            var recovered = service.recover(passwordAfterRecovery.challengeToken(), backup.backupCodes().get(1));
            var replacement = service.reenroll(recovered.challengeToken());
            var replacementCodes = service.confirm(null, replacement.enrollmentToken(),
                    code(totp, replacement.secret()), true);
            assertThat(replacementCodes.backupCodes())
                    .hasSize(8)
                    .doesNotContainAnyElementsOf(backup.backupCodes());
            var replacementLogin = fixture.transactions().execute(tx -> service.challengeFor(owner, null, true));
            UUID signedIn = service.verify(replacementLogin.challengeToken(), code(totp, replacement.secret()),
                    result -> result.user().getId());
            assertThat(signedIn).isEqualTo(actor);
        }
    }

    private static String code(TotpServiceImpl totp, String secret) {
        return totp.generateCode(secret, Instant.now().getEpochSecond());
    }
}
