package com.bf.auth.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.service.AuthIdentityTransactions;
import com.bf.auth.service.IdentityChallengeStore;
import com.bf.auth.service.IdentityProofs;
import com.bf.auth.service.impl.TotpServiceImpl;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

@EnabledIfEnvironmentVariable(
        named = "AUTH_TEST_JDBC_URL",
        matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/auth_identity_test")
class MfaLifecyclePostgresTest {
    static IdentityFixture fixture;
    static IdentityChallengeStore store;
    final IdentityProofs proofs = new IdentityProofs();

    @BeforeAll
    static void start() {
        fixture = new IdentityFixture();
        store = new IdentityChallengeStore(fixture.runtime);
    }

    @AfterAll
    static void stop() {
        if (fixture != null) {
            fixture.close();
        }
    }

    String issue(UUID actor) {
        String hash = proofs.hash(proofs.issue());
        fixture.transactions()
                .executeWithoutResult(
                        s -> {
                            fixture.runtime.queryForObject(
                                    "select set_config('bf.auth_subject',?,true)",
                                    String.class,
                                    actor.toString());
                            fixture.runtime.queryForObject(
                                    "select id from users where id=? for update",
                                    UUID.class,
                                    actor);
                            long revision = store.lockState(actor);
                            store.issueMfa(
                                    hash,
                                    actor,
                                    "MFA_VERIFY",
                                    revision,
                                    store.episode(actor, true),
                                    null);
                        });
        return hash;
    }

    @Test
    void challengeChurnPreservesEpisodeDeadlineAndFailedBudget() {
        UUID actor = fixture.pending();
        String first = issue(actor);
        var before = fixture.transactions().execute(s -> store.episode(actor, false));
        for (int i = 0; i < 3; i++) {
            fixture.transactions().executeWithoutResult(s -> store.failed(store.mfa(first, true)));
        }
        String next = issue(actor);
        var after = fixture.transactions().execute(s -> store.episode(actor, false));
        assertThat(after.id()).isEqualTo(before.id());
        assertThat(after.deadline()).isEqualTo(before.deadline());
        assertThat(after.failures()).isEqualTo(3);
        assertThat(store.mfa(first, false).consumedAt()).isNotNull();
        assertThat(store.mfa(next, false).failures()).isZero();
    }

    @Test
    void concurrentFailuresCannotExceedAccountOrChallengeCap() throws Exception {
        UUID actor = fixture.pending();
        String hash = issue(actor);
        var barrier = new CyclicBarrier(6);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 6; i++) {
                futures.add(
                        executor.submit(
                                () -> {
                                    barrier.await();
                                    try {
                                        fixture.transactions()
                                                .executeWithoutResult(
                                                        s -> {
                                                            fixture.runtime.queryForObject(
                                                                    "select"
                                                                        + " set_config('bf.auth_subject',?,true)",
                                                                    String.class,
                                                                    actor.toString());
                                                            fixture.runtime.queryForObject(
                                                                    "select id from users where"
                                                                        + " id=? for update",
                                                                    UUID.class,
                                                                    actor);
                                                            store.lockState(actor);
                                                            store.failed(store.mfa(hash, true));
                                                        });
                                        return true;
                                    } catch (IdentityOperationException exhausted) {
                                        return false;
                                    }
                                }));
            }
            int successes = 0;
            for (var future : futures) {
                if (future.get(15, TimeUnit.SECONDS)) {
                    successes++;
                }
            }
            assertThat(successes).isEqualTo(5);
        }
        assertThat(store.mfa(hash, false).failures()).isEqualTo(5);
        assertThat(fixture.transactions().execute(s -> store.episode(actor, false)).failures())
                .isEqualTo(5);
    }

    @Test
    void failedAttemptCommitsBeforeAuthenticationErrorIsThrown() {
        UUID actor = fixture.pending();
        String hash = issue(actor);
        var transactions =
                new AuthIdentityTransactions(
                        new DataSourceTransactionManager(fixture.runtime.getDataSource()));
        int attempts = transactions.required(() -> store.failed(store.mfa(hash, true)));
        assertThatThrownBy(
                        () -> {
                            if (attempts > 0) {
                                throw new IdentityOperationException(401, "INVALID_MFA_CODE");
                            }
                        })
                .isInstanceOf(IdentityOperationException.class);
        assertThat(store.mfa(hash, false).failures()).isEqualTo(1);
    }

    @Test
    void bootstrapIssuanceAndRebindingAreDeniedToRuntime() {
        UUID actor = fixture.pending(), grant = UUID.randomUUID();
        fixture.root.update(
                "insert into "
                        + fixture.schema
                        + ".auth_mfa_bootstrap_authorizations(id,user_id,security_revision,approval_reference,expires_at)"
                        + " values (?,?,0,'QA approval',clock_timestamp()+interval '10 minutes')",
                grant,
                actor);
        assertThatThrownBy(
                        () ->
                                fixture.runtime.update(
                                        "insert into"
                                            + " auth_mfa_bootstrap_authorizations(id,user_id,"
                                            + "security_revision,approval_reference,expires_at)"
                                            + " values"
                                            + " (?,?,0,'unauthorized',clock_timestamp()+interval"
                                            + " '10 minutes')",
                                        UUID.randomUUID(),
                                        actor))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(
                        () ->
                                fixture.runtime.update(
                                        "update auth_mfa_bootstrap_authorizations set"
                                            + " approval_reference='unauthorized' where id=?",
                                        grant))
                .isInstanceOf(DataAccessException.class);
        assertThat(
                        fixture.runtime.queryForObject(
                                "select approval_reference from auth_mfa_bootstrap_authorizations"
                                    + " where id=?",
                                String.class,
                                grant))
                .isEqualTo("QA approval");
    }

    @Test
    void encryptedFactorTransitionsInvalidateChallengesWithoutRewritingLegacySecret() {
        UUID actor = fixture.pending();
        String legacy = new TotpServiceImpl().generateSecret();
        fixture.root.update(
                "update "
                        + fixture.schema
                        + ".users set two_factor_secret=?,two_factor_enabled=true where id=?",
                legacy,
                actor);
        long before = fixture.revision(actor);
        fixture.transactions()
                .executeWithoutResult(s -> store.installFactor(actor, "QA ciphertext"));
        assertThat(fixture.revision(actor)).isEqualTo(before + 1);
        fixture.root.update(
                "delete from " + fixture.schema + ".auth_mfa_factors where user_id=?", actor);
        assertThat(fixture.revision(actor)).isEqualTo(before + 2);
        String unchanged =
                fixture.root.queryForObject(
                        "select two_factor_secret from " + fixture.schema + ".users where id=?",
                        String.class,
                        actor);
        assertThat(unchanged.equals(legacy)).isTrue();
    }

    @Test
    void factorInstallAndBootstrapConsumeRollbackTogether() {
        UUID actor = fixture.pending(), grant = UUID.randomUUID();
        String hash = proofs.hash(proofs.issue());
        fixture.root.update(
                "insert into "
                        + fixture.schema
                        + ".auth_mfa_bootstrap_authorizations(id,user_id,security_revision,approval_reference,expires_at)"
                        + " values (?,?,0,'QA approval',clock_timestamp()+interval '10 minutes')",
                grant,
                actor);
        fixture.transactions()
                .executeWithoutResult(
                        s -> {
                            store.lockState(actor);
                            store.issueMfa(
                                    hash,
                                    actor,
                                    "MFA_INITIAL_ENROLL",
                                    0,
                                    store.episode(actor, true),
                                    new IdentityChallengeStore.Bootstrap(
                                            grant, 0, Instant.now().plusSeconds(600)));
                        });
        assertThatThrownBy(
                        () ->
                                fixture.transactions()
                                        .executeWithoutResult(
                                                s -> {
                                                    store.installFactor(actor, "QA ciphertext");
                                                    store.consumeBootstrap(store.mfa(hash, true));
                                                    throw new IllegalStateException(
                                                            "owned rollback");
                                                }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(store.factor(actor)).isNull();
        assertThat(
                        fixture.root.queryForObject(
                                "select consumed_at is null from "
                                        + fixture.schema
                                        + ".auth_mfa_bootstrap_authorizations where id=?",
                                Boolean.class,
                                grant))
                .isTrue();
        assertThat(fixture.revision(actor)).isZero();
    }
}
