package com.bf.auth.identity;

import com.bf.auth.service.impl.PasswordResetTokenServiceImpl;
import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.net.URI;
import java.net.Socket;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.AUTH;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.CANARIES;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.GATEWAY;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.HTTP;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.JSON;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.fixture;
import static org.assertj.core.api.Assertions.assertThat;

/** Actual packaged replicas; no repository doubles or production test hooks. */
@EnabledIfEnvironmentVariable(named = "AUTH_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/auth_identity_test")
class PasswordResetProvidersPostgresTest {
    private static final BCryptPasswordEncoder PASSWORDS = new BCryptPasswordEncoder();
    private static final String BEFORE = "BeforeReset123@";
    private static final String FIRST = "FirstReset123@";
    private static final String SECOND = "SecondReset123@";
    private static final String RESET = "/api/v1/auth/reset-password";
    private static String schema;

    record Actor(UUID id, String email, String token) {}
    record State(boolean used, String usedAt, long revision, Long identityRevision, int audits, int effects) {}

    @BeforeAll static void start() throws Exception {
        CANARIES.addAll(List.of(BEFORE, FIRST, SECOND));
        IdentityLifecycleProvidersPostgresTest.start();
        schema = fixture.schema;
        try {
            // Observations are transactional, private to this disposable fixture, and contain no credentials.
            sql("create table reset_observations(user_id uuid, kind text, transaction_id bigint)");
            sql("create table reset_faults(user_id uuid primary key, point text)");
            sql("grant select,insert on reset_observations to " + fixture.role);
            sql("grant select on reset_faults to " + fixture.role);
            sql("""
                create function observe_reset() returns trigger language plpgsql set search_path from current as $$
                declare actor uuid; kind text;
                begin
                  if TG_TABLE_NAME='users' then
                    if OLD.password_hash is not distinct from NEW.password_hash then return NEW; end if;
                    actor=NEW.id; kind='password';
                  elsif TG_TABLE_NAME='password_reset_tokens' then
                    if OLD.used or not NEW.used then return NEW; end if;
                    actor=NEW.user_id; kind='consume';
                  elsif TG_TABLE_NAME='auth_access_user_state' then
                    actor=NEW.user_id; kind='revision';
                  else
                    if NEW.action<>'USER_REVOKE' then return NEW; end if;
                    actor=NEW.user_id; kind='audit';
                  end if;
                  if exists(select 1 from reset_faults f where f.user_id=actor and f.point=kind) then
                    raise exception 'Owned reset fixture fault';
                  end if;
                  insert into reset_observations values(actor,kind,txid_current());
                  return NEW;
                end $$
                """);
            sql("create trigger observe_password after update of password_hash on users for each row execute function observe_reset()");
            sql("create trigger observe_consume after update on password_reset_tokens for each row execute function observe_reset()");
            sql("create trigger observe_revoke after insert on auth_access_revocation_events for each row execute function observe_reset()");
            sql("create trigger observe_revision after update on auth_access_user_state for each row execute function observe_reset()");
            sql("""
                create function fail_reset_commit() returns trigger language plpgsql set search_path from current as $$
                begin
                  if NEW.used and exists(select 1 from reset_faults where user_id=NEW.user_id and point='commit') then
                    raise exception 'Owned reset commit fault';
                  end if;
                  return NEW;
                end $$
                """);
            sql("create constraint trigger reset_commit_fault after update on password_reset_tokens deferrable initially deferred for each row execute function fail_reset_commit()");
        } catch (Throwable failure) {
            IdentityLifecycleProvidersPostgresTest.stop();
            throw failure;
        }
    }

    @BeforeEach void prepareCase() throws Exception {
        new IdentityLifecycleProvidersPostgresTest().respectNormalGatewayBudgetBetweenCases();
    }

    @AfterAll static void stop() throws Exception {
        IdentityLifecycleProvidersPostgresTest.stop();
    }

    private static void sql(String statement) {
        try (var connection = fixture.root.getDataSource().getConnection(); var command = connection.createStatement()) {
            command.execute("set search_path to " + schema + ",public");
            command.execute(statement);
        } catch (Exception failure) {
            throw new IllegalStateException("Owned fixture DDL failed", failure);
        }
    }

    private Actor actor() {
        UUID id = UUID.randomUUID(), tenant = UUID.randomUUID(), branch = UUID.randomUUID();
        String email = "reset-" + id + "@example.invalid";
        fixture.root.update("insert into " + schema + ".tenants(id,tenant_code,tenant_name) values (?,?,'Reset QA')", tenant, tenant.toString());
        fixture.root.update("insert into " + schema + ".branches(id,tenant_id,branch_code,name,is_default) values (?,?,'QA','QA',true)", branch, tenant);
        fixture.root.update("insert into " + schema + ".users(id,tenant_id,username,email,full_name,status,role_code,password_hash) values (?,?,?,?,'QA','ACTIVE','OWNER',?)",
                id, tenant, email, email, PASSWORDS.encode(BEFORE));
        fixture.root.update("update " + schema + ".tenants set owner_id=? where id=?", id, tenant);
        String token = IdentityLifecycleProvidersPostgresTest.token();
        CANARIES.add(token);
        fixture.root.update("insert into " + schema + ".password_reset_tokens(user_id,token_hash,expires_at) values (?,?,clock_timestamp()+interval '30 minutes')",
                id, PasswordResetTokenServiceImpl.hashToken(token));
        return new Actor(id, email, token);
    }

    private int reset(Actor actor, String password, int replica) throws Exception {
        return IdentityLifecycleProvidersPostgresTest.post(AUTH.get(replica), RESET,
                Map.of("token", actor.token(), "newPassword", password), null).status();
    }

    private State state(Actor actor) {
        var values = fixture.root.queryForMap("select used,used_at from " + schema + ".password_reset_tokens where user_id=?", actor.id());
        return new State((Boolean) values.get("used"), String.valueOf(values.get("used_at")),
                fixture.root.queryForObject("select revision from " + schema + ".auth_access_user_state where user_id=?", Long.class, actor.id()),
                fixture.root.queryForObject("select (select revision from " + schema + ".auth_identity_state where user_id=?)", Long.class, actor.id()),
                fixture.root.queryForObject("select count(*) from " + schema + ".auth_access_revocation_events where user_id=?", Integer.class, actor.id()),
                fixture.root.queryForObject("select count(*) from " + schema + ".reset_observations where user_id=?", Integer.class, actor.id()));
    }

    private void passwordIs(Actor actor, String expected) {
        String hash = fixture.root.queryForObject("select password_hash from " + schema + ".users where id=?", String.class, actor.id());
        assertThat(PASSWORDS.matches(expected, hash)).as("persisted password matches expected actor outcome").isTrue();
    }

    private void committedOnce(Actor actor) {
        assertThat(state(actor).used()).isTrue();
        assertThat(fixture.root.queryForObject("select count(*) from " + schema + ".reset_observations where user_id=? and kind='password'", Integer.class, actor.id())).isEqualTo(1);
        assertThat(fixture.root.queryForObject("select count(*) from " + schema + ".reset_observations where user_id=? and kind='consume'", Integer.class, actor.id())).isEqualTo(1);
        assertThat(fixture.root.queryForObject("select count(*) from " + schema + ".reset_observations where user_id=? and kind='audit'", Integer.class, actor.id())).isEqualTo(1);
        assertThat(fixture.root.queryForObject("select count(*) from " + schema + ".reset_observations where user_id=? and kind='revision'", Integer.class, actor.id())).isPositive();
        assertThat(fixture.root.queryForObject("select count(distinct transaction_id) from " + schema + ".reset_observations where user_id=?", Integer.class, actor.id()))
                .as("token, password, revisions and JDBC audit share one transaction; loser has no committed revision effect").isEqualTo(1);
    }

    private Connection lock(Actor actor, String table, String column) throws Exception {
        Connection connection = fixture.root.getDataSource().getConnection();
        connection.setAutoCommit(false);
        try (var statement = connection.prepareStatement("select " + column + " from " + schema + "." + table + " where " + column + "=? for update")) {
            statement.setObject(1, actor.id());
            statement.executeQuery().close();
        }
        return connection;
    }

    private static void await(BooleanSupplier condition, String reason) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as(reason).isLessThan(deadline);
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5));
        }
    }

    private int waiting() {
        return fixture.root.queryForObject("select count(*) from pg_stat_activity where usename=? and wait_event_type='Lock'", Integer.class, fixture.role);
    }

    private void evidence(String entry) throws Exception {
        Files.writeString(IdentityLifecycleProvidersPostgresTest.output.resolve("reset-effects.log"), entry + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    @Test void sameTokenAcrossReplicasCommitsOneReset() throws Exception {
        Actor actor = actor();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor(); var connection = lock(actor, "users", "id")) {
            var first = executor.submit(() -> reset(actor, FIRST, 0));
            var second = executor.submit(() -> reset(actor, SECOND, 1));
            // Baseline: both wait on the user write; corrected: one on user, one on token CAS.
            await(() -> waiting() == 2, "both actual Auth replicas reached a PostgreSQL lock wait");
            evidence("concurrentActualReplicas=2 observedLockWaiters=" + waiting());
            connection.commit();
            int a = first.get(30, TimeUnit.SECONDS), b = second.get(30, TimeUnit.SECONDS);
            evidence("resetStatuses=" + a + "," + b + " committedPasswordEffects=" + fixture.root.queryForObject(
                    "select count(*) from " + schema + ".reset_observations where user_id=? and kind='password'", Integer.class, actor.id()));
            assertThat(List.of(a, b)).containsExactlyInAnyOrder(200, 400);
            passwordIs(actor, a == 200 ? FIRST : SECOND);
            committedOnce(actor);
        }
    }

    @Test void consumedTokenReplayCannotChangePassword() throws Exception {
        Actor actor = actor();
        assertThat(reset(actor, FIRST, 0)).isEqualTo(200);
        State committed = state(actor);
        assertThat(reset(actor, SECOND, 1)).isEqualTo(400);
        assertThat(state(actor)).isEqualTo(committed);
        passwordIs(actor, FIRST);
        committedOnce(actor);
    }

    @Test void expiryAfterTokenLockWaitCannotCommit() throws Exception {
        Actor actor = actor();
        State before = state(actor);
        // Set the deadline before holding the row; actual time passes while the request waits.
        fixture.root.update("update " + schema + ".password_reset_tokens set expires_at=clock_timestamp()+interval '3 seconds' where user_id=?", actor.id());
        try (var executor = Executors.newVirtualThreadPerTaskExecutor(); var connection = lock(actor, "password_reset_tokens", "user_id")) {
            var pending = executor.submit(() -> reset(actor, FIRST, 0));
            await(() -> waiting() >= 1, "reset reached held token row");
            assertThat(fixture.root.queryForObject("select expires_at>clock_timestamp() from " + schema + ".password_reset_tokens where user_id=?", Boolean.class, actor.id()))
                    .as("token still valid when actual application is already waiting on its row").isTrue();
            evidence("expiryCase=validAtObservedTokenLockWait");
            await(() -> Boolean.TRUE.equals(fixture.root.queryForObject("select expires_at<=clock_timestamp() from " + schema + ".password_reset_tokens where user_id=?", Boolean.class, actor.id())), "absolute database deadline elapsed");
            connection.commit();
            assertThat(pending.get(30, TimeUnit.SECONDS)).isEqualTo(400);
        }
        assertThat(state(actor)).isEqualTo(before);
        passwordIs(actor, BEFORE);
    }

    private void failureRollsBack(String point) throws Exception {
        Actor actor = actor();
        State before = state(actor);
        fixture.root.update("insert into " + schema + ".reset_faults values (?,?)", actor.id(), point);
        assertThat(reset(actor, FIRST, 0)).isBetween(500, 599);
        assertThat(state(actor)).isEqualTo(before);
        passwordIs(actor, BEFORE);
        fixture.root.update("delete from " + schema + ".reset_faults where user_id=?", actor.id());
        assertThat(reset(actor, SECOND, 1)).isEqualTo(200);
        passwordIs(actor, SECOND);
        committedOnce(actor);
    }

    @Test void resetPasswordFailureRollsBackConsumption() throws Exception { failureRollsBack("password"); }
    @Test void revocationAuditFailureRollsBackPasswordAndConsumption() throws Exception { failureRollsBack("audit"); }
    @Test void transactionCommitFailureDoesNotAcknowledgeSuccess() throws Exception { failureRollsBack("commit"); }

    private String login(Actor actor, String password, int replica) throws Exception {
        var response = IdentityLifecycleProvidersPostgresTest.post(AUTH.get(replica), "/api/v1/auth/login", Map.of("email", actor.email(), "password", password), null);
        assertThat(response.status()).isEqualTo(200);
        String jwt = response.body().path("data").path("accessToken").asText();
        assertThat(!jwt.isBlank()).as("actual password login issued credential").isTrue();
        CANARIES.add(jwt);
        return jwt;
    }

    private int protectedRead(int port, String jwt) throws Exception {
        UUID user = UUID.fromString(SignedJWT.parse(jwt).getJWTClaimsSet().getSubject());
        UUID tenant = fixture.root.queryForObject("select tenant_id from " + schema + ".users where id=?", UUID.class, user);
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/auth/switch-tenant"))
                .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + jwt).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("tenantId", tenant))))
                .build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Test void committedResetRevokesOldJwtAcrossReplicas() throws Exception {
        Actor actor = actor(), other = actor();
        String old = login(actor, BEFORE, 0), independent = login(other, BEFORE, 1);
        for (int port : AUTH) assertThat(protectedRead(port, old)).isEqualTo(200);
        for (int port : GATEWAY) assertThat(protectedRead(port, old)).isEqualTo(200);
        var result = IdentityLifecycleProvidersPostgresTest.post(GATEWAY.getFirst(), RESET, Map.of("token", actor.token(), "newPassword", FIRST), null);
        assertThat(result.status()).isEqualTo(200);
        for (int port : AUTH) {
            assertThat(protectedRead(port, old)).isEqualTo(401);
            assertThat(protectedRead(port, independent)).isEqualTo(200);
        }
        for (int port : GATEWAY) {
            assertThat(protectedRead(port, old)).isEqualTo(401);
            assertThat(protectedRead(port, independent)).isEqualTo(200);
        }
        login(actor, FIRST, 1);
        committedOnce(actor);
    }

    @Test void lostResetResponseDoesNotAllowSecondPasswordChange() throws Exception {
        Actor actor = actor();
        // Send the real request, observe its DB commit independently, then drop the socket
        // without reading any response bytes. The caller has no successful acknowledgment.
        byte[] body = JSON.writeValueAsBytes(Map.of("token", actor.token(), "newPassword", FIRST));
        try (var socket = new Socket("127.0.0.1", AUTH.getFirst())) {
            socket.setSoTimeout(20000);
            socket.getOutputStream().write(("POST " + RESET + " HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\nContent-Length: "
                    + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().write(body);
            socket.getOutputStream().flush();
            await(() -> state(actor).used(), "actual reset committed before response socket is discarded");
        }
        State committed = state(actor);
        assertThat(reset(actor, SECOND, 1)).isEqualTo(400);
        assertThat(state(actor)).isEqualTo(committed);
        passwordIs(actor, FIRST);
        committedOnce(actor);
    }

    @Test void invalidExpiredAndValidationOnlyHaveNoEffects() throws Exception {
        Actor actor = actor();
        State before = state(actor);
        var response = HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + AUTH.getFirst() + RESET + "/validate?token=" + actor.token()))
                .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.path("data").path("valid").asBoolean()).isTrue();
        assertThat(state(actor)).isEqualTo(before);
        assertThat(reset(new Actor(actor.id(), actor.email(), "invalid"), FIRST, 1)).isEqualTo(400);
        fixture.root.update("update " + schema + ".password_reset_tokens set expires_at=clock_timestamp()-interval '1 minute' where user_id=?", actor.id());
        assertThat(reset(actor, FIRST, 0)).isEqualTo(400);
        assertThat(state(actor)).isEqualTo(before);
        passwordIs(actor, BEFORE);
        fixture.root.update("update " + schema + ".password_reset_tokens set expires_at=clock_timestamp()+interval '30 minutes' where user_id=?", actor.id());
        assertThat(reset(actor, FIRST, 1)).isEqualTo(200);
        assertThat(reset(actor, SECOND, 0)).isEqualTo(400);
        committedOnce(actor);
    }

    @Test void concurrentDistinctUsersRemainIndependent() throws Exception {
        Actor first = actor(), second = actor();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = executor.submit(() -> reset(first, FIRST, 0));
            var b = executor.submit(() -> reset(second, SECOND, 1));
            assertThat(a.get(30, TimeUnit.SECONDS)).isEqualTo(200);
            assertThat(b.get(30, TimeUnit.SECONDS)).isEqualTo(200);
        }
        passwordIs(first, FIRST);
        passwordIs(second, SECOND);
        committedOnce(first);
        committedOnce(second);
    }
}
