package com.bf.auth.identity;

import org.springframework.dao.DataAccessException;
import com.bf.auth.service.impl.TotpServiceImpl;
import com.bf.auth.service.IdentityChallengeStore;
import com.bf.auth.service.IdentityProofs;
import com.bf.auth.exception.IdentityOperationException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named="AUTH_TEST_JDBC_URL",matches="jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/auth_identity_test")
class RegistrationLifecyclePostgresTest {
    static IdentityFixture fixture;
    @BeforeAll static void start() { fixture=new IdentityFixture(); }
    @AfterAll static void stop() { if(fixture!=null)fixture.close(); }

    @Test void revisionTracksPasswordStatusRoleMembershipAndAbaChanges() {
        UUID actor=fixture.pending();
        fixture.runtime.update("insert into auth_identity_state(user_id) values (?)",actor);
        long before=fixture.revision(actor);
        fixture.root.update("update "+fixture.schema+".users set status='LOCKED' where id=?",actor);
        fixture.root.update("update "+fixture.schema+".users set status='PENDING_STORE' where id=?",actor);
        fixture.root.update("update "+fixture.schema+".users set password_hash='fixture-hash',role_code='OWNER' where id=?",actor);
        UUID role=fixture.root.queryForObject("select id from "+fixture.schema+".roles where role_code='OWNER'",UUID.class);
        fixture.root.update("insert into "+fixture.schema+".user_roles(user_id,role_id) values (?,?)",actor,role);
        fixture.root.update("delete from "+fixture.schema+".user_roles where user_id=?",actor);
        assertThat(fixture.revision(actor)).isEqualTo(before+5);
        fixture.root.update("update "+fixture.schema+".users set full_name='Renamed' where id=?",actor);
        assertThat(fixture.revision(actor)).isEqualTo(before+5);
    }

    @Test void challengeCompletionRollsBackAndNeverPersistsRawProof() {
        UUID actor=fixture.pending(); var proofs=new IdentityProofs(); String proof=proofs.issue();
        var store=new IdentityChallengeStore(fixture.runtime); var tx=fixture.transactions();
        tx.executeWithoutResult(s -> {store.lockState(actor);store.issue(proofs.hash(proof),actor,"FIRST_STORE",0,store.now().plusSeconds(1800));});
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            store.completeRegistration(proofs.hash(proof),0,"a".repeat(64),"{\"tenantId\":\"safe\"}");
            throw new IllegalStateException("fixture rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(store.find(proofs.hash(proof),false).consumedAt()).isNull();
        assertThat(fixture.root.queryForObject("select row_to_json(c)::text from "+fixture.schema+
                ".auth_identity_challenges c where proof_hash=?",String.class,proofs.hash(proof))).doesNotContain(proof);
    }

    @Test void expiryIsCheckedAfterWaitingForTheChallengeLock() throws Exception {
        UUID actor=fixture.pending(); var proofs=new IdentityProofs(); var store=new IdentityChallengeStore(fixture.runtime);
        String hash=proofs.hash(proofs.issue());
        fixture.transactions().executeWithoutResult(s -> {store.lockState(actor);store.issue(hash,actor,"FIRST_STORE",0,store.now().plusSeconds(1800));});
        try(Connection lock=fixture.runtime.getDataSource().getConnection();var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            lock.setAutoCommit(false);
            try(var statement=lock.prepareStatement("select proof_hash from auth_identity_challenges where proof_hash=? for update")) {
                statement.setString(1,hash);statement.executeQuery().close();
            }
            CountDownLatch started=new CountDownLatch(1);
            var waiting=executor.submit(() -> fixture.transactions().execute(s -> {
                started.countDown();store.find(hash,true);
                store.completeRegistration(hash,0,"b".repeat(64),"{}"); return true;
            }));
            assertThat(started.await(5,TimeUnit.SECONDS)).isTrue();
            // Expire the owned fixture row while retaining the lock; no wall-clock sleeps.
            try(var statement=lock.prepareStatement("update auth_identity_challenges set created_at=clock_timestamp()-interval '2 hours',expires_at=clock_timestamp()-interval '1 hour' where proof_hash=?")) {
                statement.setString(1,hash);statement.executeUpdate();
            }
            lock.commit();
            assertThatThrownBy(() -> waiting.get(10,TimeUnit.SECONDS)).hasCauseInstanceOf(IdentityOperationException.class);
        }
        assertThat(store.find(hash,false).consumedAt()).isNull();
    }

    @Test void additiveMigrationsPreserveLegacyIdentityAndIssueNoGrants() {
        try(var legacy=new IdentityFixture("10")) {
            UUID actor=legacy.pending();
            String secret=new TotpServiceImpl().generateSecret();
            legacy.root.update("update "+legacy.schema+".users set status='ACTIVE',role_code='SUPER_ADMIN',two_factor_enabled=true,two_factor_secret=? where id=?",secret,actor);
            String before=legacy.root.queryForObject("select row_to_json(u)::text from "+legacy.schema+".users u where id=?",String.class,actor);
            Flyway.configure().dataSource(legacy.root.getDataSource()).schemas(legacy.schema).defaultSchema(legacy.schema)
                    .locations("filesystem:"+IdentityFixture.REPO.resolve("auth-service/src/main/resources/db/migration").toString().replace('\\','/')).load().migrate();
            String after=legacy.root.queryForObject("select row_to_json(u)::text from "+legacy.schema+".users u where id=?",String.class,actor);
            if (after != null) {
                after = after.replace(",\"branch_id\":null", "").replace("\"branch_id\":null,", "");
            }
            assertThat(before.equals(after)).as("legacy identity byte-equivalent SQL projection").isTrue();
            for(String table:new String[]{"auth_identity_state","auth_mfa_bootstrap_authorizations","auth_mfa_factors"})
                assertThat(legacy.root.queryForObject("select count(*) from "+legacy.schema+"."+table,Integer.class)).isZero();
        }
    }

    @Test void runtimeRoleCannotChangeSchemaAndMigrationDoesNotBootstrapAccounts() {
        assertThatThrownBy(() -> fixture.runtime.execute("alter table auth_identity_challenges add column unsafe text"))
                .isInstanceOf(DataAccessException.class);
        UUID actor=fixture.pending();
        assertThat(fixture.root.queryForObject("select count(*) from "+fixture.schema+".auth_mfa_bootstrap_authorizations where user_id=?",Integer.class,actor)).isZero();
        assertThat(fixture.runtime.queryForObject("select rolsuper or rolbypassrls from pg_roles where rolname=current_user",Boolean.class)).isFalse();
    }
}

/** Owned schemas/roles only; shared by the DB and actual-binary acceptance suites. */
final class IdentityFixture implements AutoCloseable {
    static final Path REPO=Path.of(System.getProperty("user.dir")).getParent();
    final String schema="identity_"+UUID.randomUUID().toString().replace("-","");
    final String role=schema+"_app";
    final String password=new IdentityProofs().issue();
    final String url=System.getenv("AUTH_TEST_JDBC_URL");
    final JdbcTemplate root;
    final JdbcTemplate runtime;

    IdentityFixture() { this(null); }
    IdentityFixture(String target) {
        if(url==null || !url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/auth_identity_test")
                || !System.getenv("BF_QA_RUN_ID").matches("[a-f0-9]{32}")) throw new IllegalStateException("Owned QA database required");
        root=new JdbcTemplate(new DriverManagerDataSource(url,System.getenv("AUTH_TEST_DB_USER"),System.getenv("AUTH_TEST_DB_PASSWORD")));
        root.execute("create extension if not exists \"uuid-ossp\" with schema public");
        root.execute("create schema "+schema);
        try {
            var migration = Flyway.configure().dataSource(root.getDataSource()).schemas(schema).defaultSchema(schema)
                    .locations("filesystem:"+REPO.resolve("auth-service/src/main/resources/db/migration").toString().replace('\\','/'));
            if(target!=null)migration.target(target);
            migration.load().migrate();
            root.execute("create role "+role+" login nosuperuser nobypassrls nocreatedb nocreaterole noinherit password '"+password+"'");
            root.execute("grant usage on schema "+schema+" to "+role);
            root.execute("grant select,insert,update,delete on all tables in schema "+schema+" to "+role);
            if(target==null){
                root.execute("revoke insert,update,delete on "+schema+".auth_mfa_bootstrap_authorizations from "+role);
                root.execute("grant update(consumed_at) on "+schema+".auth_mfa_bootstrap_authorizations to "+role);
            }
        } catch(RuntimeException failure) {
            root.execute("drop schema if exists "+schema+" cascade");root.execute("drop role if exists "+role);throw failure;
        }
        runtime=new JdbcTemplate(new DriverManagerDataSource(url+"?currentSchema="+schema,role,password));
    }
    UUID pending() {
        UUID actor=UUID.randomUUID();
        root.update("insert into "+schema+".users(id,username,email,full_name,status) values (?,?,?,?,'PENDING_STORE')",
                actor,"u"+actor,"e"+actor+"@example.invalid","Fixture");
        return actor;
    }
    long revision(UUID actor) { return root.queryForObject("select revision from "+schema+".auth_identity_state where user_id=?",Long.class,actor); }
    TransactionTemplate transactions() { return new TransactionTemplate(new DataSourceTransactionManager(runtime.getDataSource())); }
    @Override public void close() {
        root.execute("drop schema if exists "+schema+" cascade");root.execute("drop role if exists "+role);
    }
}
