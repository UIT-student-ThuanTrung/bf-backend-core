package com.bf.auth.identity;

import com.bf.auth.service.AccessRevocationStore;
import com.bf.auth.service.AccessVerificationService;
import com.bf.auth.service.IdentityChallengeStore;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import com.bf.auth.exception.RevocationOperationException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named="AUTH_TEST_JDBC_URL",matches="jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/auth_identity_test")
class RevocationStorePostgresTest {
    static IdentityFixture fixture;
    static AccessRevocationStore store;
    @BeforeAll static void start(){fixture=new IdentityFixture();store=new AccessRevocationStore(fixture.runtime);}
    @AfterAll static void stop(){if(fixture!=null)fixture.close();}
    UUID user(){UUID id=fixture.pending();fixture.root.update("update "+fixture.schema+".users set status='ACTIVE' where id=?",id);return id;}
    UUID tenant(){UUID id=UUID.randomUUID();fixture.root.update("insert into "+fixture.schema+".tenants(id,tenant_code,tenant_name) values (?,?,'QA')",id,id.toString());return id;}
    @Test void tokenRevokeRetryHasOneTombstoneAndAudit() {
        UUID user=user();String key=AccessVerificationService.digest(UUID.randomUUID().toString());
        for(int i=0;i<2;i++)fixture.transactions().executeWithoutResult(s->store.revokeToken(key,user,Instant.now().plusSeconds(100)));
        assertThat(store.tombstoned(key)).isTrue();
        assertThat(fixture.root.queryForObject("select count(*) from "+fixture.schema+".auth_access_revocation_events where event_key=?",Integer.class,key)).isEqualTo(1);
    }
    @Test void concurrentLogoutHasOneDurableEffect() throws Exception {
        UUID user=user();String key=AccessVerificationService.digest(UUID.randomUUID().toString());var barrier=new CyclicBarrier(2);
        try(var executor=Executors.newFixedThreadPool(2)) {
            var a=executor.submit(()->{barrier.await();fixture.transactions().executeWithoutResult(s->store.revokeToken(key,user,Instant.now().plusSeconds(100)));return true;});
            var b=executor.submit(()->{barrier.await();fixture.transactions().executeWithoutResult(s->store.revokeToken(key,user,Instant.now().plusSeconds(100)));return true;});
            assertThat(a.get(10,TimeUnit.SECONDS)).isTrue();assertThat(b.get(10,TimeUnit.SECONDS)).isTrue();
        }
        assertThat(fixture.root.queryForObject("select count(*) from "+fixture.schema+".auth_access_token_revocations where token_key=?",Integer.class,key)).isEqualTo(1);
    }
    @Test void auditFailureRollsBackTombstone() {
        UUID user=user();String key=AccessVerificationService.digest(UUID.randomUUID().toString());
        fixture.root.execute("alter table "+fixture.schema+".auth_access_revocation_events add constraint qa_reject check(action <> 'TOKEN_REVOKE') not valid");
        try { assertThatThrownBy(()->fixture.transactions().executeWithoutResult(s->store.revokeToken(key,user,Instant.now().plusSeconds(100)))).isInstanceOf(RuntimeException.class);assertThat(store.tombstoned(key)).isFalse(); }
        finally {fixture.root.execute("alter table "+fixture.schema+".auth_access_revocation_events drop constraint qa_reject");}
        UUID tenant=tenant();long userBefore=store.issuance(user,null).userRevision(),tenantBefore=store.issuance(user,tenant).tenantRevision();
        fixture.root.execute("alter table "+fixture.schema+".auth_access_revocation_events add constraint qa_reject check(action='NEVER') not valid");
        try {
            assertThatThrownBy(()->fixture.transactions().executeWithoutResult(tx->store.revokeUser(user))).isInstanceOf(RuntimeException.class);
            assertThatThrownBy(()->fixture.transactions().executeWithoutResult(tx->store.revokeTenant(tenant))).isInstanceOf(RuntimeException.class);
            assertThat(store.issuance(user,null).userRevision()).isEqualTo(userBefore);
            assertThat(store.issuance(user,tenant).tenantRevision()).isEqualTo(tenantBefore);
        } finally {fixture.root.execute("alter table "+fixture.schema+".auth_access_revocation_events drop constraint qa_reject");}
    }
    @Test void userRevokeIsIsolatedAndMonotonic() {
        UUID a=user(),b=user();long before=store.issuance(a,null).userRevision(),other=store.issuance(b,null).userRevision();
        fixture.transactions().executeWithoutResult(s->store.revokeUser(a));
        assertThat(store.issuance(a,null).userRevision()).isEqualTo(before+1);assertThat(store.issuance(b,null).userRevision()).isEqualTo(other);
    }
    @Test void tenantUnlockNeverRestoresPreviousRevision() {
        UUID tenant=tenant(),user=user();long before=store.issuance(user,tenant).tenantRevision();
        fixture.transactions().executeWithoutResult(s->{store.revokeTenant(tenant);fixture.runtime.update("update tenants set status='SUSPENDED' where id=?",tenant);});
        fixture.root.update("update "+fixture.schema+".tenants set status='ACTIVE' where id=?",tenant);
        assertThat(store.issuance(user,tenant).tenantRevision()).isGreaterThan(before);
    }
    @Test void challengeOnlyChurnDoesNotRevokeAccessRevision() {
        UUID user=user();long before=store.issuance(user,null).userRevision();var challenges=new IdentityChallengeStore(fixture.runtime);
        fixture.transactions().executeWithoutResult(s->{challenges.lockState(user);challenges.episode(user,true);});
        assertThat(store.issuance(user,null).userRevision()).isEqualTo(before);
        fixture.root.update("update "+fixture.schema+".users set password_hash='security-mutation' where id=?",user);
        assertThat(store.issuance(user,null).userRevision()).isGreaterThan(before);
    }
    @Test void persistedStateSurvivesStoreReconstruction() {
        UUID user=user();String key=AccessVerificationService.digest(UUID.randomUUID().toString());
        fixture.transactions().executeWithoutResult(s->store.revokeToken(key,user,Instant.now().plusSeconds(100)));
        assertThat(new AccessRevocationStore(fixture.runtime).tombstoned(key)).isTrue();
    }
    @Test void requiredMetadataMissingDoesNotBecomeRevisionZero() {
        UUID user=user();fixture.root.update("delete from "+fixture.schema+".auth_access_user_state where user_id=?",user);
        assertThatThrownBy(()->store.issuance(user,null)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(()->fixture.transactions().executeWithoutResult(tx->store.revokeUser(user)))
                .isInstanceOf(RuntimeException.class);
        assertThat(fixture.root.queryForObject("select count(*) from "+fixture.schema+".auth_access_user_state where user_id=?",Integer.class,user)).isZero();
    }
    @Test void supportIssuanceRevalidatesAbsoluteExpiryAfterRowLockWait() throws Exception {
        UUID admin=user(),tenant=tenant(),session=UUID.randomUUID();
        fixture.root.update("insert into "+fixture.schema+".tenant_support_access_logs(id,admin_id,tenant_id,ticket_number,reason,expires_at) values (?,?,?,'QA','QA',clock_timestamp()+interval '2 seconds')",session,admin,tenant);
        try(var connection=fixture.root.getDataSource().getConnection();var executor=Executors.newSingleThreadExecutor()) {
            connection.setAutoCommit(false);
            try(var statement=connection.prepareStatement("select id from "+fixture.schema+".tenant_support_access_logs where id=? for update")) {
                statement.setObject(1,session);statement.executeQuery().close();
            }
            var pending=executor.submit(()->fixture.transactions().execute(tx->store.supportDeadline(session,admin,tenant)));
            try {
                long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                while(!Boolean.TRUE.equals(fixture.root.queryForObject("select exists(select 1 from pg_stat_activity where usename=? and wait_event_type='Lock')",Boolean.class,fixture.role))) {
                    assertThat(System.nanoTime()).as("issuance reached row lock").isLessThan(until);
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5));
                }
                while(Boolean.TRUE.equals(fixture.root.queryForObject("select expires_at>clock_timestamp() from "+fixture.schema+".tenant_support_access_logs where id=?",Boolean.class,session))) {
                    assertThat(System.nanoTime()).as("absolute database expiry bounded").isLessThan(until);
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5));
                }
                connection.commit();
                assertThatThrownBy(()->pending.get(5,TimeUnit.SECONDS)).hasCauseInstanceOf(RevocationOperationException.class);
            } finally { connection.rollback(); }
        }
    }

}
