package com.bf.auth.identity;

import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.AUTH;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.CANARIES;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.GATEWAY;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.HTTP;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.JSON;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.accessGrants;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.admin;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.code;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.fixture;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.loginMfa;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.staffActor;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.staffContext;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.staffLogin;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.staffTenant;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.verifyMfa;

import static org.assertj.core.api.Assertions.assertThat;

import com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.Admin;
import com.fasterxml.jackson.databind.JsonNode;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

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
import java.util.concurrent.locks.LockSupport;

/** Owned PostgreSQL and packaged Auth/Gateway acceptance checks for US-58/US-19. */
@EnabledIfEnvironmentVariable(
        named = "AUTH_TEST_JDBC_URL",
        matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/auth_identity_test")
class PlatformTenantProvidersPostgresTest {
    record Reply(int status, JsonNode body) {
        JsonNode data() {
            return body.path("data");
        }
    }

    @BeforeAll
    static void startProviders() throws Exception {
        IdentityLifecycleProvidersPostgresTest.start();
    }

    @AfterAll
    static void stopProviders() throws Exception {
        IdentityLifecycleProvidersPostgresTest.stop();
    }

    @BeforeEach
    void renewRegistry() throws Exception {
        accessGrants();
    }

    static String access(Admin actor) throws Exception {
        var verified = verifyMfa(loginMfa(actor, 0), code(actor.secret()), 1);
        assertThat(verified.status()).isEqualTo(200);
        String token = verified.body().path("data").path("accessToken").asText();
        assertThat(token).isNotBlank();
        CANARIES.add(token);
        return token;
    }

    static String resource(UUID tenant) {
        return "/api/v1/platform/tenants/" + tenant;
    }

    static Map<String, String> lock(String status, String reason) {
        return Map.of("status", status, "reason", reason);
    }

    static Map<String, String> confirm(String status, String reason, String proof) {
        return Map.of("status", status, "reason", reason, "lockProof", proof);
    }

    static String prepare(String token, UUID tenant, String status, String reason)
            throws Exception {
        var result =
                call(
                        GATEWAY.getFirst(),
                        "POST",
                        resource(tenant) + "/prepare-lock",
                        token,
                        lock(status, reason));
        assertThat(result.status()).isEqualTo(200);
        String proof = result.data().path("lockProof").asText();
        assertThat(proof).matches("[A-Za-z0-9_-]{43}");
        CANARIES.add(proof);
        return proof;
    }

    static Reply call(int port, String method, String path, String token, Object body)
            throws Exception {
        var builder =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .timeout(Duration.ofSeconds(20));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        var response =
                HTTP.send(
                        builder.method(
                                        method,
                                        body == null
                                                ? HttpRequest.BodyPublishers.noBody()
                                                : HttpRequest.BodyPublishers.ofString(
                                                        JSON.writeValueAsString(body)))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        JsonNode json =
                response.body().isBlank()
                        ? JSON.createObjectNode()
                        : JSON.readTree(response.body());
        return new Reply(response.statusCode(), json);
    }

    static int audits(UUID tenant, String action) {
        return fixture.root.queryForObject(
                "select count(*) from "
                        + fixture.schema
                        + ".platform_audit_logs where target_tenant_id=? and action=?",
                Integer.class,
                tenant,
                action);
    }

    static String status(UUID tenant) {
        return fixture.root.queryForObject(
                "select status from " + fixture.schema + ".tenants where id=?",
                String.class,
                tenant);
    }

    static boolean unused(UUID tenant) {
        return fixture.root.queryForObject(
                "select bool_and(used_at is null) from "
                        + fixture.schema
                        + ".auth_tenant_lock_confirmations where tenant_id=?",
                Boolean.class,
                tenant);
    }

    @Test
    void managementRequiresCompletedMfaAndDeniesTenantRoles() throws Exception {
        var actor = admin(true);
        UUID tenant = staffTenant();
        String temporary = loginMfa(actor, 0);
        assertThat(call(GATEWAY.getLast(), "GET", resource(tenant), temporary, null).status())
                .isIn(401, 403);
        var verified = verifyMfa(temporary, code(actor.secret()), 1);
        assertThat(verified.status()).isEqualTo(200);
        String token = verified.body().path("data").path("accessToken").asText();
        CANARIES.add(token);
        assertThat(call(AUTH.getFirst(), "GET", resource(tenant), token, null).status())
                .isEqualTo(200);
        var staff = staffActor();
        var login =
                staffLogin(
                        GATEWAY.getFirst(),
                        staff.username(),
                        staff.pin(),
                        staffContext(staff.tenant(), staff.branch()));
        assertThat(login.status()).isEqualTo(200);
        String staffToken = login.body().path("data").path("accessToken").asText();
        CANARIES.add(staffToken);
        assertThat(call(GATEWAY.getLast(), "GET", resource(tenant), staffToken, null).status())
                .isEqualTo(403);
        assertThat(
                        call(
                                        AUTH.getLast(),
                                        "POST",
                                        resource(tenant) + "/prepare-lock",
                                        staffToken,
                                        lock("SUSPENDED", "Denied"))
                                .status())
                .isEqualTo(403);
        String tenants = "/api/v1/platform/tenants";
        String root = resource(tenant);
        String audit = "/api/v1/platform/audit-logs";
        UUID session = UUID.randomUUID();
        for (String path : List.of(tenants, tenants + "/metrics", root, root + "/audit-logs",
                root + "/support-sessions", audit, audit + "/" + UUID.randomUUID())) {
            assertThat(call(AUTH.getLast(), "GET", path, staffToken, null).status()).as(path).isEqualTo(403);
        }
        for (String path : List.of(root + "/status", root + "/subscription", root + "/support-access")) {
            String method = path.endsWith("support-access") ? "POST" : "PUT";
            var input = switch (path.substring(path.lastIndexOf('/') + 1)) {
                case "status" -> lock("SUSPENDED", "Denied status update");
                case "subscription" -> Map.of("plan", "GROWTH", "reason", "Denied plan update");
                case "support-access" -> Map.of("ticketNumber", "QA-19", "reason", "Denied support",
                        "durationMinutes", 15, "consentBasis", "TOS-8.2", "consentVerified", true);
                default -> throw new AssertionError(path);
            };
            assertThat(call(AUTH.getLast(), method, path, staffToken, input).status()).as(path).isEqualTo(403);
        }
        for (String prefix : List.of(tenants, root)) {
            String path = prefix + "/support-sessions/" + session;
            assertThat(call(AUTH.getLast(), "DELETE", path, staffToken, null).status()).as(path).isEqualTo(403);
        }
        assertThat(audits(tenant, "TENANT_LOCK_PREPARED")).isZero();
    }

    @Test
    void searchDetailAndMetricsExposeNoCredentials() throws Exception {
        String token = access(admin(true));
        var owner = staffActor();
        String email = "owner" + UUID.randomUUID() + "@example.invalid",
                phone = "09" + System.nanoTime();
        fixture.root.update(
                "update " + fixture.schema + ".users set email=?,phone=? where id=?",
                email,
                phone,
                owner.user());
        fixture.root.update(
                "update " + fixture.schema + ".tenants set owner_id=? where id=?",
                owner.user(),
                owner.tenant());
        for (String query : List.of("qa-" + owner.tenant(), phone, email)) {
            var result =
                    call(
                            GATEWAY.getLast(),
                            "GET",
                            "/api/v1/platform/tenants?search=" + query + "&status=ACTIVE",
                            token,
                            null);
            assertThat(result.status()).isEqualTo(200);
            assertThat(result.data().path("content").toString())
                    .contains(owner.tenant().toString());
            assertThat(result.body().toString().toLowerCase(Locale.ROOT))
                    .doesNotContain("password", "pinhash", "twofactorsecret");
        }
        var detail = call(AUTH.getLast(), "GET", resource(owner.tenant()), token, null);
        assertThat(detail.status()).isEqualTo(200);
        assertThat(detail.data().path("ownerEmail").asText()).isEqualTo(email);
        assertThat(detail.body().toString()).doesNotContain(owner.pin());
        assertThat(audits(owner.tenant(), "TENANT_READ")).isEqualTo(1);
        var metrics =
                call(GATEWAY.getFirst(), "GET", "/api/v1/platform/tenants/metrics", token, null);
        assertThat(metrics.status()).isEqualTo(200);
        assertThat(metrics.data().path("totalTenants").asLong())
                .isEqualTo(
                        fixture.root.queryForObject(
                                "select count(*) from " + fixture.schema + ".tenants", Long.class));
        String planExpiry = "2027-01-10T00:00:00Z";
        var changedPlan =
                call(
                        GATEWAY.getLast(),
                        "PUT",
                        resource(owner.tenant()) + "/subscription",
                        token,
                        Map.of(
                                "plan",
                                "GROWTH",
                                "planExpiresAt",
                                planExpiry,
                                "reason",
                                "Owned plan management verification"));
        assertThat(changedPlan.status()).isEqualTo(200);
        assertThat(changedPlan.data().path("subscriptionPlan").asText()).isEqualTo("GROWTH");
        assertThat(changedPlan.data().path("planExpiresAt").asText()).isEqualTo(planExpiry);
        assertThat(audits(owner.tenant(), "CHANGE_SUBSCRIPTION_PLAN")).isEqualTo(1);
        var filtered =
                call(
                        AUTH.getLast(),
                        "GET",
                        "/api/v1/platform/tenants?search=qa-"
                                + owner.tenant()
                                + "&status=ACTIVE&plan=GROWTH",
                        token,
                        null);
        assertThat(filtered.status()).isEqualTo(200);
        assertThat(filtered.data().path("content").get(0).path("id").asText())
                .isEqualTo(owner.tenant().toString());
        assertThat(
                        fixture.root.queryForObject(
                                "select subscription_plan from "
                                        + fixture.schema
                                        + ".tenants where id=?",
                                String.class,
                                owner.tenant()))
                .isEqualTo("GROWTH");
    }

    @Test
    void proofBindsActorTenantStatusExactReasonAndExpiresInFiveMinutes() throws Exception {
        String token = access(admin(true)), other = access(admin(true));
        UUID tenant = staffTenant(), foreign = staffTenant();
        var request = lock("SUSPENDED", "Exact reason");
        assertThat(
                        call(AUTH.getFirst(), "PUT", resource(tenant) + "/status", token, request)
                                .status())
                .isEqualTo(409);
        String proof = prepare(token, tenant, "SUSPENDED", "Exact reason");
        assertThat(status(tenant)).isEqualTo("ACTIVE");
        assertThat(audits(tenant, "TENANT_LOCK")).isZero();
        assertThat(
                        fixture.root.queryForObject(
                                "select expires_at-created_at=interval '5 minutes' and"
                                        + " proof_hash<>? from "
                                        + fixture.schema
                                        + ".auth_tenant_lock_confirmations where tenant_id=?",
                                Boolean.class,
                                proof,
                                tenant))
                .isTrue();
        for (var attempt :
                List.of(
                        confirm("INACTIVE", "Exact reason", proof),
                        confirm("SUSPENDED", "Exact reason ", proof))) {
            assertThat(
                            call(
                                            AUTH.getLast(),
                                            "PUT",
                                            resource(tenant) + "/status",
                                            token,
                                            attempt)
                                    .status())
                    .isEqualTo(409);
        }
        assertThat(
                        call(
                                        GATEWAY.getLast(),
                                        "PUT",
                                        resource(foreign) + "/status",
                                        token,
                                        confirm("SUSPENDED", "Exact reason", proof))
                                .status())
                .isEqualTo(409);
        assertThat(
                        call(
                                        AUTH.getLast(),
                                        "PUT",
                                        resource(tenant) + "/status",
                                        other,
                                        confirm("SUSPENDED", "Exact reason", proof))
                                .status())
                .isEqualTo(409);
        assertThat(unused(tenant)).isTrue();
        assertThat(
                        call(
                                        GATEWAY.getLast(),
                                        "PUT",
                                        resource(tenant) + "/status",
                                        token,
                                        confirm("SUSPENDED", "Exact reason", proof))
                                .status())
                .isEqualTo(200);
        assertThat(status(tenant)).isEqualTo("SUSPENDED");
        assertThat(unused(tenant)).isFalse();
        assertThat(audits(tenant, "TENANT_LOCK")).isEqualTo(1);
        assertThat(
                        fixture.root.queryForObject(
                                "select details::text from "
                                        + fixture.schema
                                        + ".platform_audit_logs where target_tenant_id=? and"
                                        + " action='TENANT_LOCK_PREPARED'",
                                String.class,
                                tenant))
                .doesNotContain(proof);
    }

    @Test
    void expiredAndRevisionStaleProofsCannotChangeTenant() throws Exception {
        String token = access(admin(true));
        UUID expired = staffTenant(), stale = staffTenant();
        String first = prepare(token, expired, "INACTIVE", "Expiry");
        fixture.root.update(
                "update "
                        + fixture.schema
                        + ".auth_tenant_lock_confirmations set created_at=created_at-interval '6"
                        + " minutes',expires_at=expires_at-interval '6 minutes' where tenant_id=?",
                expired);
        assertThat(
                        call(
                                        AUTH.getLast(),
                                        "PUT",
                                        resource(expired) + "/status",
                                        token,
                                        confirm("INACTIVE", "Expiry", first))
                                .status())
                .isEqualTo(409);
        String second = prepare(token, stale, "SUSPENDED", "Revision");
        fixture.root.update(
                "update "
                        + fixture.schema
                        + ".auth_access_tenant_state set revision=revision+1 where tenant_id=?",
                stale);
        assertThat(
                        call(
                                        GATEWAY.getLast(),
                                        "PUT",
                                        resource(stale) + "/status",
                                        token,
                                        confirm("SUSPENDED", "Revision", second))
                                .status())
                .isEqualTo(409);
        for (UUID id : List.of(expired, stale)) {
            assertThat(status(id)).isEqualTo("ACTIVE");
            assertThat(unused(id)).isTrue();
            assertThat(audits(id, "TENANT_LOCK")).isZero();
        }
    }

    @Test
    void expiryIsRecheckedAfterWaitingForTenantLock() throws Exception {
        String token = access(admin(true));
        UUID tenant = staffTenant();
        String proof = prepare(token, tenant, "SUSPENDED", "Wait expiry");
        try (var connection = fixture.root.getDataSource().getConnection();
                var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            connection.setAutoCommit(false);
            try (var statement =
                    connection.prepareStatement(
                            "select id from "
                                    + fixture.schema
                                    + ".tenants where id=? for update")) {
                statement.setObject(1, tenant);
                statement.executeQuery().close();
            }
            var confirmation =
                    executor.submit(
                            () ->
                                    call(
                                            AUTH.getLast(),
                                            "PUT",
                                            resource(tenant) + "/status",
                                            token,
                                            confirm("SUSPENDED", "Wait expiry", proof)));
            try {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (!fixture.root.queryForObject(
                        "select exists(select 1 from pg_stat_activity where usename=? and"
                                + " wait_event_type='Lock' and query ilike '%tenants%for update%')",
                        Boolean.class, fixture.role)) {
                    assertThat(confirmation.isDone()).isFalse();
                    assertThat(System.nanoTime()).isLessThan(deadline);
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
                }
                fixture.root.update(
                        "update "
                                + fixture.schema
                                + ".auth_tenant_lock_confirmations set"
                                + " created_at=created_at-interval '6 minutes',"
                                + " expires_at=expires_at-interval '6 minutes' where tenant_id=?",
                        tenant);
            } finally {
                connection.rollback();
            }
            assertThat(confirmation.get(20, TimeUnit.SECONDS).status()).isEqualTo(409);
        }
        assertThat(status(tenant)).isEqualTo("ACTIVE");
        assertThat(unused(tenant)).isTrue();
        assertThat(audits(tenant, "TENANT_LOCK")).isZero();
    }

    @Test
    void planChangeWaitingForTenantLockCannotUndoACommittedSuspension() throws Exception {
        String token = access(admin(true));
        UUID tenant = staffTenant();
        var plan = Map.of("plan", "GROWTH", "reason", "Owned concurrent plan verification");
        assertThat(
                        call(
                                        AUTH.getFirst(),
                                        "PUT",
                                        resource(UUID.randomUUID()) + "/subscription",
                                        token,
                                        plan)
                                .status())
                .isEqualTo(404);
        try (var connection = fixture.root.getDataSource().getConnection();
                var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            connection.setAutoCommit(false);
            try (var statement =
                    connection.prepareStatement(
                            "select id from "
                                    + fixture.schema
                                    + ".tenants where id=? for update")) {
                statement.setObject(1, tenant);
                statement.executeQuery().close();
            }
            var planChange =
                    executor.submit(
                            () ->
                                    call(
                                            AUTH.getLast(),
                                            "PUT",
                                            resource(tenant) + "/subscription",
                                            token,
                                            plan));
            try {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (!fixture.root.queryForObject(
                        "select exists(select 1 from pg_stat_activity where usename=?"
                                + " and wait_event_type='Lock')",
                        Boolean.class,
                        fixture.role)) {
                    assertThat(planChange.isDone()).isFalse();
                    assertThat(System.nanoTime()).isLessThan(deadline);
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
                }
                // Hold the same row as a concurrent status transaction, then commit its lock.
                try (var statement =
                        connection.prepareStatement(
                                "update "
                                        + fixture.schema
                                        + ".tenants set status='SUSPENDED',"
                                        + " suspension_reason='Concurrent QA lock',"
                                        + " suspended_at=clock_timestamp() where id=?")) {
                    statement.setObject(1, tenant);
                    assertThat(statement.executeUpdate()).isEqualTo(1);
                }
                connection.commit();
            } finally {
                connection.rollback();
            }
            var changed = planChange.get(20, TimeUnit.SECONDS);
            assertThat(changed.status()).isEqualTo(200);
            assertThat(changed.data().path("status").asText()).isEqualTo("SUSPENDED");
            assertThat(changed.data().path("subscriptionPlan").asText()).isEqualTo("GROWTH");
        }
        assertThat(status(tenant)).isEqualTo("SUSPENDED");
        assertThat(audits(tenant, "CHANGE_SUBSCRIPTION_PLAN")).isEqualTo(1);
        assertThat(audits(tenant, "TENANT_UNLOCK")).isZero();
    }

    @Test
    void concurrentConfirmationHasOneEffectAndUnlockCannotReuseProof() throws Exception {
        String token = access(admin(true));
        UUID tenant = staffTenant();
        String proof = prepare(token, tenant, "SUSPENDED", "Concurrent");
        var body = confirm("SUSPENDED", "Concurrent", proof);
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var firstConfirmation =
                    executor.submit(
                            () -> {
                                barrier.await(5, TimeUnit.SECONDS);
                                return call(
                                                AUTH.getFirst(),
                                                "PUT",
                                                resource(tenant) + "/status",
                                                token,
                                                body)
                                        .status();
                            });
            var secondConfirmation =
                    executor.submit(
                            () -> {
                                barrier.await(5, TimeUnit.SECONDS);
                                return call(
                                                GATEWAY.getLast(),
                                                "PUT",
                                                resource(tenant) + "/status",
                                                token,
                                                body)
                                        .status();
                            });
            assertThat(firstConfirmation.get(30, TimeUnit.SECONDS)).isEqualTo(200);
            assertThat(secondConfirmation.get(30, TimeUnit.SECONDS)).isEqualTo(200);
        }
        assertThat(audits(tenant, "TENANT_LOCK")).isEqualTo(1);
        assertThat(
                        call(
                                        AUTH.getLast(),
                                        "PUT",
                                        resource(tenant) + "/status",
                                        token,
                                        lock("ACTIVE", "Unlock"))
                                .status())
                .isEqualTo(200);
        assertThat(call(AUTH.getFirst(), "PUT", resource(tenant) + "/status", token, body).status())
                .isEqualTo(409);
        assertThat(status(tenant)).isEqualTo("ACTIVE");
    }

    @Test
    void auditFailureRollsBackProofStatusAndRevisionTogether() throws Exception {
        String token = access(admin(true));
        UUID tenant = staffTenant();
        String proof = prepare(token, tenant, "INACTIVE", "Rollback");
        long revision =
                fixture.root.queryForObject(
                        "select revision from "
                                + fixture.schema
                                + ".auth_access_tenant_state where tenant_id=?",
                        Long.class,
                        tenant);
        fixture.root.execute(
                "create function "
                        + fixture.schema
                        + ".reject_lock_audit() returns trigger language plpgsql as $$ begin if"
                        + " NEW.action='TENANT_LOCK' then raise exception 'owned QA audit failure';"
                        + " end if; return NEW; end $$");
        fixture.root.execute(
                "create trigger reject_lock_audit before insert on "
                        + fixture.schema
                        + ".platform_audit_logs for each row execute function "
                        + fixture.schema
                        + ".reject_lock_audit()");
        try {
            assertThat(
                            call(
                                            AUTH.getFirst(),
                                            "PUT",
                                            resource(tenant) + "/status",
                                            token,
                                            confirm("INACTIVE", "Rollback", proof))
                                    .status())
                    .isEqualTo(503);
        } finally {
            fixture.root.execute(
                    "drop trigger reject_lock_audit on " + fixture.schema + ".platform_audit_logs");
            fixture.root.execute("drop function " + fixture.schema + ".reject_lock_audit()");
        }
        assertThat(status(tenant)).isEqualTo("ACTIVE");
        assertThat(unused(tenant)).isTrue();
        assertThat(
                        fixture.root.queryForObject(
                                "select revision from "
                                        + fixture.schema
                                        + ".auth_access_tenant_state where tenant_id=?",
                                Long.class,
                                tenant))
                .isEqualTo(revision);
        assertThat(audits(tenant, "TENANT_LOCK")).isZero();
        assertThat(
                        call(
                                        GATEWAY.getLast(),
                                        "PUT",
                                        resource(tenant) + "/status",
                                        token,
                                        confirm("INACTIVE", "Rollback", proof))
                                .status())
                .isEqualTo(200);
    }

    @Test
    void supportConsentExpiryAndUuidCaseAreEnforcedAcrossReplicas() throws Exception {
        String token = access(admin(true));
        UUID tenant = staffTenant(), foreign = staffTenant();
        var denied =
                call(
                        AUTH.getFirst(),
                        "POST",
                        resource(tenant) + "/support-access",
                        token,
                        Map.of(
                                "ticketNumber",
                                "QA-58",
                                "reason",
                                "Owned support",
                                "durationMinutes",
                                15,
                                "consentBasis",
                                "TOS-8.2",
                                "consentVerified",
                                false));
        assertThat(denied.status()).isEqualTo(400);
        assertThat(audits(tenant, "SUPPORT_ACCESS_GRANTED")).isZero();
        assertThat(
                        fixture.root.queryForObject(
                                "select count(*) from "
                                        + fixture.schema
                                        + ".tenant_support_access_logs where tenant_id=?",
                                Integer.class,
                                tenant))
                .isZero();
        var granted =
                call(
                        GATEWAY.getFirst(),
                        "POST",
                        resource(tenant) + "/support-access",
                        token,
                        Map.of(
                                "ticketNumber",
                                "QA-58",
                                "reason",
                                "Owned support",
                                "durationMinutes",
                                15,
                                "consentBasis",
                                "TOS-8.2",
                                "consentVerified",
                                true));
        assertThat(granted.status()).isEqualTo(201);
        String support = granted.data().path("accessToken").asText();
        CANARIES.add(support);
        UUID session = UUID.fromString(granted.data().path("sessionId").asText());
        for (int port :
                List.of(AUTH.getFirst(), AUTH.getLast(), GATEWAY.getFirst(), GATEWAY.getLast())) {
            assertThat(
                            call(
                                            port,
                                            "GET",
                                            resource(tenant)
                                                    .toUpperCase(Locale.ROOT)
                                                    .replace(
                                                            "/API/V1/PLATFORM/TENANTS/",
                                                            "/api/v1/platform/tenants/"),
                                            support,
                                            null)
                                    .status())
                    .isEqualTo(200);
            assertThat(call(port, "GET", resource(foreign), support, null).status()).isIn(401, 403);
            assertThat(call(port, "GET", "/api/v1/platform/tenants", support, null).status())
                    .isIn(401, 403);
            assertThat(
                            call(
                                            port,
                                            "PUT",
                                            resource(tenant) + "/status",
                                            support,
                                            lock("ACTIVE", "Denied"))
                                    .status())
                    .isIn(401, 403);
        }
        assertThat(
                        fixture.root.queryForObject(
                                "select consent_basis from "
                                        + fixture.schema
                                        + ".tenant_support_access_logs where id=?",
                                String.class,
                                session))
                .isEqualTo("TOS-8.2");
        assertThat(audits(tenant, "TENANT_READ")).isEqualTo(4);
        fixture.root.update(
                "update "
                        + fixture.schema
                        + ".tenant_support_access_logs set expires_at=clock_timestamp()-interval '1"
                        + " second' where id=?",
                session);
        for (int port :
                List.of(AUTH.getFirst(), AUTH.getLast(), GATEWAY.getFirst(), GATEWAY.getLast())) {
            assertThat(call(port, "GET", resource(tenant), support, null).status()).isEqualTo(401);
        }
        var history =
                call(AUTH.getLast(), "GET", resource(tenant) + "/support-sessions", token, null);
        assertThat(history.status()).isEqualTo(200);
        assertThat(history.data().path("content").get(0).has("isActive")).isTrue();
        assertThat(history.data().path("content").get(0).path("isActive").asBoolean()).isFalse();
    }
}
