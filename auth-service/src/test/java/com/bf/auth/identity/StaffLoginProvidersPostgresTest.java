package com.bf.auth.identity;

import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.AUTH;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.CANARIES;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.GATEWAY;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.HTTP;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.JSON;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.fixture;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.staffActor;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.staffBranch;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.staffContext;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.staffLogin;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.staffTenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.auth.service.IdentityProofs;
import com.bf.auth.service.StaffLoginAttemptService;
import com.bf.auth.service.impl.LoginAttemptServiceImpl;
import com.bf.common.multitenancy.TenantContextHolder;
import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jwt.SignedJWT;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

@EnabledIfEnvironmentVariable(
        named = "AUTH_TEST_JDBC_URL",
        matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/auth_identity_test")
class StaffLoginProvidersPostgresTest {
    private record Reply(int status, JsonNode data) {}

    @BeforeAll
    static void start() throws Exception {
        IdentityLifecycleProvidersPostgresTest.start();
    }

    @AfterAll
    static void stop() throws Exception {
        IdentityLifecycleProvidersPostgresTest.stop();
    }

    @BeforeEach
    void renewOwnedServiceRegistry() throws Exception {
        IdentityLifecycleProvidersPostgresTest.accessGrants();
    }

    @Test
    void fiveFailuresCommitAcrossReplicasAndCorrectPinCannotBypassLock() throws Exception {
        var actor = staffActor();
        for (int attempt = 0; attempt < 5; attempt++) {
            assertThat(
                            staffLogin(
                                            AUTH.get(attempt % 2),
                                            actor.username(),
                                            "999999",
                                            staffContext(actor.tenant(), actor.branch()))
                                    .status())
                    .isEqualTo(401);
        }
        assertThat(
                        staffLogin(
                                        AUTH.getLast(),
                                        actor.username(),
                                        actor.pin(),
                                        staffContext(actor.tenant(), actor.branch()))
                                .status())
                .isEqualTo(401);
        assertThat(failures(actor.tenant(), actor.username().toLowerCase(Locale.ROOT)))
                .isEqualTo(5);
        assertThat(
                        fixture.root.queryForObject(
                                "SELECT locked_until BETWEEN clock_timestamp() + interval '4"
                                    + " minutes' AND clock_timestamp() + interval '5 minutes' FROM "
                                        + fixture.schema
                                        + ".staff_login_attempts WHERE tenant_id=? AND username=?",
                                Boolean.class,
                                actor.tenant(),
                                actor.username().toLowerCase(Locale.ROOT)))
                .isTrue();
        assertThat(sessionCount(actor.user())).isZero();
    }

    @Test
    void expiredLockRestartsCounterAndSuccessfulLoginClearsFailures() throws Exception {
        var actor = staffActor();
        staffLogin(
                AUTH.getFirst(),
                actor.username(),
                "999999",
                staffContext(actor.tenant(), actor.branch()));
        fixture.root.update(
                "UPDATE "
                        + fixture.schema
                        + ".staff_login_attempts SET failures=5,"
                        + " locked_until=clock_timestamp()-interval '1 second' WHERE tenant_id=?"
                        + " AND username=?",
                actor.tenant(),
                actor.username().toLowerCase(Locale.ROOT));
        assertThat(
                        staffLogin(
                                        AUTH.getLast(),
                                        actor.username(),
                                        "999999",
                                        staffContext(actor.tenant(), actor.branch()))
                                .status())
                .isEqualTo(401);
        assertThat(failures(actor.tenant(), actor.username().toLowerCase(Locale.ROOT)))
                .isEqualTo(1);
        assertThat(login(actor).status()).isEqualTo(200);
        assertThat(failures(actor.tenant(), actor.username().toLowerCase(Locale.ROOT))).isZero();
    }

    @Test
    void concurrentWrongPinsHaveOneSharedFiveAttemptBudget() throws Exception {
        var actor = staffActor();
        var barrier = new CyclicBarrier(6);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var requests =
                    IntStream.range(0, 6)
                            .mapToObj(
                                    index ->
                                            executor.submit(
                                                    () -> {
                                                        barrier.await(10, TimeUnit.SECONDS);
                                                        return staffLogin(
                                                                        AUTH.get(index % 2),
                                                                        actor.username(),
                                                                        "999999",
                                                                        staffContext(
                                                                                actor.tenant(),
                                                                                actor.branch()))
                                                                .status();
                                                    }))
                            .toList();
            for (var request : requests) {
                assertThat(request.get(20, TimeUnit.SECONDS)).isEqualTo(401);
            }
        }
        assertThat(failures(actor.tenant(), actor.username().toLowerCase(Locale.ROOT)))
                .isEqualTo(5);
    }

    @Test
    void managerUsesSixDigitsAndPasswordOrPlatformRolesCannotUseStaffLogin() throws Exception {
        var manager = staffActor();
        assertThat(login(manager).status()).isEqualTo(200);
        var legacy =
                staffActor(manager.tenant(), manager.branch(), "legacy_manager", "1234", "MANAGER");
        assertThat(login(legacy).status()).isEqualTo(401);
        var owner = staffActor(manager.tenant(), manager.branch(), "not_staff", "123456", "OWNER");
        assertThat(login(owner).status()).isEqualTo(401);
        var inconsistent =
                staffActor(
                        manager.tenant(),
                        manager.branch(),
                        "privileged_membership",
                        "5678",
                        "CASHIER");
        fixture.root.update(
                "INSERT INTO "
                        + fixture.schema
                        + ".user_roles(user_id,role_id,tenant_id)"
                        + " SELECT ?,id,? FROM "
                        + fixture.schema
                        + ".roles WHERE role_code='OWNER'",
                inconsistent.user(),
                inconsistent.tenant());
        assertThat(login(inconsistent).status()).isEqualTo(401);
        assertThat(sessionCount(inconsistent.user())).isZero();
    }

    @Test
    void refreshRotatesOnceAcrossReplicasWithAbsoluteEightHourDeadline() throws Exception {
        var actor = staffActor();
        Reply login = login(actor);
        assertThat(login.status()).isEqualTo(200);
        assertThat(login.data().path("expiresIn").asLong()).isEqualTo(900);
        var claims = SignedJWT.parse(login.data().path("accessToken").asText()).getJWTClaimsSet();
        assertThat(
                        Duration.between(
                                        claims.getIssueTime().toInstant(),
                                        claims.getExpirationTime().toInstant())
                                .getSeconds())
                .isEqualTo(900);
        String original = refreshToken(login);
        Reply rotated = refresh(AUTH.getLast(), original);
        assertThat(rotated.status()).isEqualTo(200);
        assertThat(refreshToken(rotated)).isNotEqualTo(original);
        assertThat(rotated.data().path("refreshExpiresAt"))
                .isEqualTo(login.data().path("refreshExpiresAt"));
        assertThat(refresh(AUTH.getFirst(), original).status()).isEqualTo(401);
        assertThat(
                        fixture.root.queryForObject(
                                "SELECT expires_at-created_at=interval '8 hours' FROM "
                                        + fixture.schema
                                        + ".staff_refresh_sessions WHERE user_id=?",
                                Boolean.class,
                                actor.user()))
                .isTrue();
        assertThat(
                        fixture.root.queryForObject(
                                "SELECT token_hash FROM "
                                        + fixture.schema
                                        + ".staff_refresh_sessions WHERE user_id=?",
                                String.class,
                                actor.user()))
                .isEqualTo(new IdentityProofs().hash(refreshToken(rotated)));
    }

    @Test
    void concurrentRefreshHasOneWinnerAndNoExtraAccessEffect() throws Exception {
        var actor = staffActor();
        String refresh = refreshToken(login(actor));
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first =
                    executor.submit(
                            () -> {
                                barrier.await(5, TimeUnit.SECONDS);
                                return refresh(AUTH.getFirst(), refresh).status();
                            });
            var second =
                    executor.submit(
                            () -> {
                                barrier.await(5, TimeUnit.SECONDS);
                                return refresh(AUTH.getLast(), refresh).status();
                            });
            assertThat(List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 401);
        }
        assertThat(
                        fixture.root.queryForObject(
                                "SELECT count(*) FROM "
                                        + fixture.schema
                                        + ".staff_refresh_access_tokens WHERE session_id IN (SELECT"
                                        + " id FROM "
                                        + fixture.schema
                                        + ".staff_refresh_sessions WHERE user_id=?)",
                                Integer.class,
                                actor.user()))
                .isEqualTo(2);
    }

    @Test
    void logoutOfEarlierAccessTokenRevokesRotatedSession() throws Exception {
        var actor = staffActor();
        Reply login = login(actor);
        Reply rotated = refresh(AUTH.getLast(), refreshToken(login));
        assertThat(rotated.status()).isEqualTo(200);
        assertThat(
                        post(
                                        AUTH.getFirst(),
                                        "/api/v1/auth/logout",
                                        Map.of(),
                                        login.data().path("accessToken").asText())
                                .status())
                .isEqualTo(200);
        assertThat(refresh(AUTH.getLast(), refreshToken(rotated)).status()).isEqualTo(401);
    }

    @Test
    void passwordStatusRoleBranchAndTenantChangesInvalidateRefresh() throws Exception {
        for (String change :
                List.of(
                        "password_hash=password_hash||'changed'",
                        "status='INACTIVE'",
                        "role_code='CASHIER'",
                        "branch_id=NULL")) {
            var actor = staffActor();
            String refresh = refreshToken(login(actor));
            fixture.root.update(
                    "UPDATE " + fixture.schema + ".users SET " + change + " WHERE id=?",
                    actor.user());
            assertThat(refresh(AUTH.getLast(), refresh).status()).isIn(401, 403);
        }
        var actor = staffActor();
        String refresh = refreshToken(login(actor));
        fixture.root.update(
                "UPDATE " + fixture.schema + ".tenants SET status='INACTIVE' WHERE id=?",
                actor.tenant());
        assertThat(refresh(AUTH.getLast(), refresh).status()).isIn(401, 403);
    }

    @Test
    void expiredRefreshAndForgedTenantHeadersCannotSelectAnotherIdentity() throws Exception {
        var actor = staffActor();
        Reply login = login(actor);
        String original = refreshToken(login);
        Reply gateway =
                post(
                        GATEWAY.getFirst(),
                        "/api/v1/auth/staffs/refresh",
                        Map.of("refreshToken", original),
                        null);
        assertThat(gateway.status()).isEqualTo(200);
        assertThat(gateway.data().path("tenantId").asText()).isEqualTo(actor.tenant().toString());
        fixture.root.update(
                "UPDATE "
                        + fixture.schema
                        + ".staff_refresh_sessions SET created_at=clock_timestamp()-interval '9"
                        + " hours', expires_at=statement_timestamp()-interval '1 hour' WHERE"
                        + " user_id=?",
                actor.user());
        assertThat(refresh(AUTH.getLast(), refreshToken(gateway)).status()).isEqualTo(401);
    }

    @Test
    void ownerOrSameBranchManagerCanUnlockWithoutActivatingDisabledStaff() throws Exception {
        var manager = staffActor();
        var target =
                staffActor(manager.tenant(), manager.branch(), "locked_cashier", "5678", "CASHIER");
        for (int attempt = 0; attempt < 5; attempt++) {
            staffLogin(
                    AUTH.getFirst(),
                    target.username(),
                    "9999",
                    staffContext(target.tenant(), target.branch()));
        }
        String bearer = login(manager).data().path("accessToken").asText();
        String policy = "/api/v1/auth/branches/current/session-policy";
        String locked = "/api/v1/auth/staffs/locked";
        var defaults = exchange("GET", AUTH.getFirst(), policy, null, bearer);
        assertThat(defaults.status()).isEqualTo(200);
        assertThat(defaults.data().path("idleMinutes").asInt()).isEqualTo(15);
        assertThat(defaults.data().path("keepKds").asBoolean(true)).isFalse();
        var settings = Map.of("idleMinutes", 12, "keepKds", true);
        assertThat(exchange("PUT", AUTH.getFirst(), policy, settings, bearer).status()).isEqualTo(200);
        var secondManager = staffActor();
        var other = login(secondManager).data().path("accessToken").asText();
        var isolated = exchange("GET", AUTH.getLast(), policy, null, other);
        assertThat(isolated.status()).isEqualTo(200);
        assertThat(isolated.data().path("idleMinutes").asInt()).isEqualTo(15);
        var foreignLocked = exchange("GET", AUTH.getLast(), locked, null, other);
        assertThat(foreignLocked.status()).isEqualTo(200);
        assertThat(foreignLocked.data().size()).isZero();
        assertThat(post(AUTH.getLast(), "/api/v1/auth/staffs/" + target.user() + "/unlock-login",
                Map.of(), other).status()).isIn(403, 404);
        var names = exchange("GET", AUTH.getLast(), locked, null, bearer);
        assertThat(names.status()).isEqualTo(200);
        assertThat(names.data().size()).isOne();
        assertThat(names.data().get(0).path("staffId").asText()).isEqualTo(target.user().toString());
        assertThat(
                        post(
                                        AUTH.getLast(),
                                        "/api/v1/auth/staffs/" + target.user() + "/unlock-login",
                                        Map.of(),
                                        bearer)
                                .status())
                .isEqualTo(200);
        assertThat(exchange("GET", AUTH.getLast(), locked, null, bearer).data().size()).isZero();
        var unlocked = login(target);
        assertThat(unlocked.status()).isEqualTo(200);
        var cashier = unlocked.data().path("accessToken").asText();
        var current = exchange("GET", AUTH.getLast(), policy, null, cashier);
        assertThat(current.data().path("idleMinutes").asInt()).isEqualTo(12);
        assertThat(current.data().path("keepKds").asBoolean()).isTrue();
        assertThat(exchange("PUT", AUTH.getFirst(), policy, settings, cashier).status()).isEqualTo(403);
        assertThat(exchange("GET", AUTH.getFirst(), locked, null, cashier).status()).isEqualTo(403);
        UUID otherBranch = staffBranch(manager.tenant(), false);
        var foreignBranch =
                staffActor(manager.tenant(), otherBranch, "other_branch", "5678", "CASHIER");
        assertThat(
                        post(
                                        AUTH.getLast(),
                                        "/api/v1/auth/staffs/"
                                                + foreignBranch.user()
                                                + "/unlock-login",
                                        Map.of(),
                                        bearer)
                                .status())
                .isEqualTo(403);
        fixture.root.update(
                "UPDATE " + fixture.schema + ".users SET status='INACTIVE' WHERE id=?",
                target.user());
        assertThat(
                        post(
                                        AUTH.getLast(),
                                        "/api/v1/auth/staffs/" + target.user() + "/unlock-login",
                                        Map.of(),
                                        bearer)
                                .status())
                .isEqualTo(200);
        assertThat(login(target).status()).isEqualTo(401);
    }

    @Test
    void tenantLockoutsRemainSeparateAndRuntimeRlsDeniesForeignRows() throws Exception {
        var first = staffActor();
        UUID tenant = staffTenant();
        var second =
                staffActor(tenant, staffBranch(tenant, true), first.username(), "5678", "CASHIER");
        staffLogin(
                AUTH.getFirst(),
                first.username(),
                "999999",
                staffContext(first.tenant(), first.branch()));
        assertThat(login(second).status()).isEqualTo(200);
        assertThat(failures(first.tenant(), first.username())).isEqualTo(1);
        try {
            TenantContextHolder.setTenantId(first.tenant());
            fixture.transactions()
                    .executeWithoutResult(
                            transaction -> {
                                var guard = new StaffLoginAttemptService(fixture.runtime);
                                guard.lockAndCheck(first.tenant(), first.username());
                                assertThat(
                                                fixture.runtime.queryForObject(
                                                        "SELECT count(*) FROM staff_login_attempts"
                                                                + " WHERE tenant_id=?",
                                                        Integer.class,
                                                        second.tenant()))
                                        .isZero();
                                assertThatThrownBy(
                                                () ->
                                                        guard.lockAndCheck(
                                                                second.tenant(), second.username()))
                                        .isInstanceOf(IllegalStateException.class);
                            });
        } finally {
            TenantContextHolder.clear();
        }
    }

    @Test
    void failedAccessMappingInsertRollsBackRefreshRotationAndAllowsRetry() throws Exception {
        var actor = staffActor();
        String original = refreshToken(login(actor));
        fixture.root.execute(
                "REVOKE INSERT ON "
                        + fixture.schema
                        + ".staff_refresh_access_tokens FROM "
                        + fixture.role);
        try {
            assertThat(refresh(AUTH.getLast(), original).status()).isGreaterThanOrEqualTo(500);
        } finally {
            fixture.root.execute(
                    "GRANT INSERT ON "
                            + fixture.schema
                            + ".staff_refresh_access_tokens TO "
                            + fixture.role);
        }
        assertThat(refresh(AUTH.getFirst(), original).status()).isEqualTo(200);
    }

    @Test
    void ownerCanUseAndLeaveAnOwnedSecondTenantButCannotSelectAForeignTenant() throws Exception {
        Owner owner = owner();
        UUID secondTenant = staffTenant();
        UUID secondBranch = staffBranch(secondTenant, true);
        fixture.root.update(
                "UPDATE " + fixture.schema + ".tenants SET owner_id=? WHERE id=?",
                owner.user(),
                secondTenant);
        var target =
                staffActor(secondTenant, secondBranch, "second_store_staff", "5678", "CASHIER");
        Reply selected =
                post(
                        AUTH.getFirst(),
                        "/api/v1/auth/login",
                        Map.of(
                                "email",
                                owner.email(),
                                "password",
                                owner.password(),
                                "tenantId",
                                secondTenant),
                        null);
        assertThat(selected.status()).isEqualTo(200);
        assertThat(selected.data().path("expiresIn").asLong()).isEqualTo(900);
        String bearer = selected.data().path("accessToken").asText();
        assertThat(SignedJWT.parse(bearer).getJWTClaimsSet().getStringClaim("branch_id"))
                .isEqualTo(secondBranch.toString());
        assertThat(
                        post(
                                        GATEWAY.getFirst(),
                                        "/api/v1/auth/staffs/" + target.user() + "/unlock-login",
                                        Map.of(),
                                        bearer)
                                .status())
                .isEqualTo(200);
        assertThat(
                        post(
                                        AUTH.getLast(),
                                        "/api/v1/auth/switch-tenant",
                                        Map.of("tenantId", owner.homeTenant()),
                                        bearer)
                                .status())
                .isEqualTo(200);
        assertThat(
                        post(
                                        AUTH.getFirst(),
                                        "/api/v1/auth/login",
                                        Map.of(
                                                "email",
                                                owner.email(),
                                                "password",
                                                owner.password(),
                                                "tenantId",
                                                staffTenant()),
                                        null)
                                .status())
                .isEqualTo(400);
    }

    @Test
    void ownerPasswordFailuresShareFifteenMinuteLockAcrossReplicas() throws Exception {
        Owner owner = owner();
        for (int attempt = 0; attempt < 5; attempt++) {
            assertThat(
                            post(
                                            AUTH.get(attempt % 2),
                                            "/api/v1/auth/login",
                                            Map.of(
                                                    "email",
                                                    owner.email(),
                                                    "password",
                                                    "WrongPassword123"),
                                            null)
                                    .status())
                    .isEqualTo(401);
        }
        assertThat(
                        post(
                                        AUTH.getLast(),
                                        "/api/v1/auth/login",
                                        Map.of(
                                                "email",
                                                owner.email(),
                                                "password",
                                                owner.password()),
                                        null)
                                .status())
                .isEqualTo(401);
        var connection =
                new LettuceConnectionFactory(
                        "127.0.0.1", Integer.parseInt(System.getenv("AUTH_TEST_REDIS_PORT")));
        try {
            connection.afterPropertiesSet();
            var redis = new StringRedisTemplate(connection);
            assertThat(redis.getExpire(LoginAttemptServiceImpl.LOCKOUT_PREFIX + owner.email()))
                    .isBetween(850L, 900L);
        } finally {
            connection.destroy();
        }
    }

    @Test
    void unassignedStaffRefreshKeepsOriginalEffectiveBranch() throws Exception {
        UUID tenant = staffTenant();
        staffBranch(tenant, true);
        UUID selectedBranch = staffBranch(tenant, false);
        var actor = staffActor(tenant, null, "unassigned_refresh", "5678", "CASHIER");
        var login =
                staffLogin(
                        AUTH.getFirst(),
                        actor.username(),
                        actor.pin(),
                        staffContext(tenant, selectedBranch));
        assertThat(login.status()).isEqualTo(200);
        String raw = login.body().path("data").path("refreshToken").asText();
        CANARIES.add(raw);
        Reply rotated = refresh(AUTH.getLast(), raw);
        assertThat(rotated.status()).isEqualTo(200);
        assertThat(
                        SignedJWT.parse(rotated.data().path("accessToken").asText())
                                .getJWTClaimsSet()
                                .getStringClaim("branch_id"))
                .isEqualTo(selectedBranch.toString());
        fixture.root.update(
                "UPDATE " + fixture.schema + ".users SET branch_id=? WHERE id=?",
                selectedBranch,
                actor.user());
        assertThat(refresh(AUTH.getFirst(), refreshToken(rotated)).status()).isEqualTo(401);
    }

    @Test
    void missingWorkingBranchNeverIssuesAccessOrRefreshCredentials() throws Exception {
        UUID tenant = staffTenant();
        var actor = staffActor(tenant, null, "no_branch", "5678", "CASHIER");
        assertThat(login(actor).status()).isEqualTo(400);
        assertThat(sessionCount(actor.user())).isZero();
    }

    private record Owner(UUID user, UUID homeTenant, String email, String password) {}

    private static Owner owner() {
        UUID tenant = staffTenant();
        UUID branch = staffBranch(tenant, true);
        var actor =
                staffActor(
                        tenant,
                        branch,
                        "owner_" + UUID.randomUUID().toString().substring(0, 8),
                        "123456",
                        "OWNER");
        String email = UUID.randomUUID() + "@example.invalid";
        String password = "Owner123@" + new IdentityProofs().issue();
        CANARIES.add(password);
        fixture.root.update(
                "UPDATE " + fixture.schema + ".users SET email=?, password_hash=? WHERE id=?",
                email,
                new BCryptPasswordEncoder().encode(password),
                actor.user());
        fixture.root.update(
                "UPDATE " + fixture.schema + ".tenants SET owner_id=? WHERE id=?",
                actor.user(),
                tenant);
        return new Owner(actor.user(), tenant, email, password);
    }

    private static Reply login(IdentityLifecycleProvidersPostgresTest.StaffActor actor)
            throws Exception {
        var response =
                staffLogin(
                        AUTH.getFirst(),
                        actor.username(),
                        actor.pin(),
                        staffContext(actor.tenant(), actor.branch()));
        return new Reply(response.status(), response.body().path("data"));
    }

    private static Reply refresh(int port, String refresh) throws Exception {
        return post(port, "/api/v1/auth/staffs/refresh", Map.of("refreshToken", refresh), null);
    }

    private static String refreshToken(Reply response) {
        String token = response.data().path("refreshToken").asText();
        assertThat(token).hasSize(43);
        CANARIES.add(token);
        return token;
    }

    private static Reply post(int port, String path, Object body, String bearer) throws Exception {
        return exchange("POST", port, path, body, bearer);
    }

    private static Reply exchange(String method, int port, String path, Object body, String bearer) throws Exception {
        var request =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .timeout(Duration.ofSeconds(15))
                        .header("Content-Type", "application/json");
        if (path.endsWith("/staffs/refresh")) {
            request.header("X-Tenant-Id", UUID.randomUUID().toString())
                    .header("X-Branch-Id", UUID.randomUUID().toString());
        }
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        var response =
                HTTP.send(
                        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                                        : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        JsonNode data = JSON.readTree(response.body()).path("data");
        for (String field : List.of("accessToken", "refreshToken")) {
            if (data.path(field).isTextual()) {
                CANARIES.add(data.path(field).asText());
            }
        }
        return new Reply(response.statusCode(), data);
    }

    private static int failures(UUID tenant, String username) {
        return fixture.root.queryForObject(
                "SELECT failures FROM "
                        + fixture.schema
                        + ".staff_login_attempts WHERE tenant_id=? AND username=?",
                Integer.class,
                tenant,
                username.toLowerCase(Locale.ROOT));
    }

    private static int sessionCount(UUID user) {
        return fixture.root.queryForObject(
                "SELECT count(*) FROM "
                        + fixture.schema
                        + ".staff_refresh_sessions WHERE user_id=?",
                Integer.class,
                user);
    }
}
