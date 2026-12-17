package com.bf.auth.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.StaffActor;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Actual packaged Auth/Gateway replicas and restricted PostgreSQL; no auth or device doubles. */
@EnabledIfEnvironmentVariable(
        named = "AUTH_TEST_JDBC_URL",
        matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/auth_identity_test")
class PosDeviceProvidersPostgresTest {
    private static final String PATH = "/api/v1/auth/pos-devices";

    @BeforeAll
    static void start() throws Exception {
        IdentityLifecycleProvidersPostgresTest.start();
    }

    @AfterAll
    static void stop() throws Exception {
        IdentityLifecycleProvidersPostgresTest.stop();
    }

    @BeforeEach
    void registry() throws Exception {
        IdentityLifecycleProvidersPostgresTest.accessGrants();
    }

    private static BranchContextProvidersPostgresTest.Reply call(
            int port, String method, String suffix, String token, Object body) throws Exception {
        return BranchContextProvidersPostgresTest.call(
                port, method, PATH + suffix, token, body, Map.of());
    }

    private static BranchContextProvidersPostgresTest.Reply call(
            String method, String suffix, String token, Object body) throws Exception {
        return call(
                IdentityLifecycleProvidersPostgresTest.GATEWAY.getFirst(),
                method,
                suffix,
                token,
                body);
    }

    private static UUID register(String token, String label) throws Exception {
        var reply =
                call("POST", "", token, Map.of("operationId", UUID.randomUUID(), "label", label));
        assertThat(reply.status()).isEqualTo(200);
        return UUID.fromString(reply.data().path("deviceId").asText());
    }

    private static StaffActor cashier(BranchContextProvidersPostgresTest.Owner owner, String role)
            throws Exception {
        return IdentityLifecycleProvidersPostgresTest.staffActor(
                owner.actor().tenant(),
                owner.actor().branch(),
                "pos_" + UUID.randomUUID().toString().replace("-", "").substring(0, 18),
                "MANAGER".equals(role) ? "654321" : "1234",
                role);
    }

    private static String token(StaffActor actor) throws Exception {
        return BranchContextProvidersPostgresTest.staffToken(actor);
    }

    @Test
    void managementRegistrationIsIdempotentAndCashierCannotRegisterOrRevoke() throws Exception {
        var owner = BranchContextProvidersPostgresTest.owner();
        var body = Map.of("operationId", UUID.randomUUID(), "label", "Counter A");
        var first = call("POST", "", owner.token(), body);
        assertThat(first.status()).isEqualTo(200);
        assertThat(call("POST", "", owner.token(), body).data().path("deviceId"))
                .isEqualTo(first.data().path("deviceId"));
        assertThat(
                        call(
                                        "POST",
                                        "",
                                        owner.token(),
                                        Map.of(
                                                "operationId",
                                                body.get("operationId"),
                                                "label",
                                                "Other"))
                                .status())
                .isEqualTo(409);
        String cashier = token(cashier(owner, "CASHIER"));
        assertThat(call("POST", "", cashier, body).status()).isEqualTo(403);
        int gateway = IdentityLifecycleProvidersPostgresTest.GATEWAY.getFirst();
        String path = "/api/v1/auth/owner-activity";
        var history = BranchContextProvidersPostgresTest.call(
                gateway, "GET", path, owner.token(), null, Map.of());
        assertThat(history.status()).isEqualTo(200);
        assertThat(history.data().path("entries").size()).isEqualTo(1);
        var entry = history.data().path("entries").get(0);
        assertThat(entry.path("action").asText()).isEqualTo("DEVICE_REGISTER");
        assertThat(entry.path("deviceId")).isEqualTo(first.data().path("deviceId"));
        assertThat(entry.path("actorId").asText()).isEqualTo(owner.actor().user().toString());
        assertThat(BranchContextProvidersPostgresTest.call(
                gateway, "GET", path, cashier, null, Map.of()).status()).isEqualTo(403);
        var other = BranchContextProvidersPostgresTest.owner();
        var isolated = BranchContextProvidersPostgresTest.call(
                gateway, "GET", path, other.token(), null, Map.of());
        assertThat(isolated.status()).isEqualTo(200);
        assertThat(isolated.data().path("entries").isArray()).isTrue();
        assertThat(isolated.data().path("entries").size()).isZero();
        assertThat(
                        call(
                                        "POST",
                                        "/" + first.data().path("deviceId").asText() + "/revoke",
                                        cashier,
                                        null)
                                .status())
                .isEqualTo(403);
        String manager = token(cashier(owner, "MANAGER"));
        UUID second = register(manager, "Counter B");
        assertThat(
                        call("POST", "/" + second + "/revoke", manager, null)
                                .data()
                                .path("status")
                                .asText())
                .isEqualTo("REVOKED");
        assertThat(call("POST", "/" + second + "/revoke", manager, null).status()).isEqualTo(200);
    }

    @Test
    void serverBindingSurvivesRefreshRotationWithoutMintingOrExtendingCredentials()
            throws Exception {
        var owner = BranchContextProvidersPostgresTest.owner();
        UUID device = register(owner.token(), "Shared POS");
        var actor = cashier(owner, "CASHIER");
        var login =
                IdentityLifecycleProvidersPostgresTest.staffLogin(
                        IdentityLifecycleProvidersPostgresTest.AUTH.getFirst(),
                        actor.username(),
                        actor.pin(),
                        IdentityLifecycleProvidersPostgresTest.staffContext(
                                actor.tenant(), actor.branch()));
        assertThat(login.status()).isEqualTo(200);
        String access = login.body().path("data").path("accessToken").asText();
        String refresh = login.body().path("data").path("refreshToken").asText();
        IdentityLifecycleProvidersPostgresTest.CANARIES.add(access);
        IdentityLifecycleProvidersPostgresTest.CANARIES.add(refresh);
        var expiry = login.body().path("data").path("refreshExpiresAt");
        assertThat(call("GET", "/current", access, null).data().path("device").isNull()).isTrue();
        var binding = call("POST", "/" + device + "/bind", access, null);
        assertThat(binding.status()).isEqualTo(200);
        assertThat(binding.body().toString()).doesNotContain("accessToken", "refreshToken");
        var rotated =
                BranchContextProvidersPostgresTest.call(
                        IdentityLifecycleProvidersPostgresTest.AUTH.getLast(),
                        "POST",
                        "/api/v1/auth/staffs/refresh",
                        null,
                        Map.of("refreshToken", refresh),
                        Map.of());
        assertThat(rotated.status()).isEqualTo(200);
        assertThat(rotated.data().path("refreshExpiresAt")).isEqualTo(expiry);
        String next = rotated.data().path("accessToken").asText();
        IdentityLifecycleProvidersPostgresTest.CANARIES.add(
                rotated.data().path("refreshToken").asText());
        assertThat(
                        call(
                                        IdentityLifecycleProvidersPostgresTest.GATEWAY.getLast(),
                                        "GET",
                                        "/current",
                                        next,
                                        null)
                                .data()
                                .path("device")
                                .path("deviceId")
                                .asText())
                .isEqualTo(device.toString());
        assertThat(call("POST", "/" + device + "/bind", next, null).status()).isEqualTo(200);
    }

    @Test
    void foreignTenantBranchAndSpoofedHeadersCannotSelectDeviceAuthority() throws Exception {
        var a = BranchContextProvidersPostgresTest.owner();
        var b = BranchContextProvidersPostgresTest.owner();
        UUID foreign = register(b.token(), "Foreign");
        assertThat(call("GET", "", a.token(), null).body().toString())
                .doesNotContain(foreign.toString());
        assertThat(call("POST", "/" + foreign + "/bind", a.token(), null).status()).isEqualTo(404);
        assertThat(call("POST", "/" + foreign + "/revoke", a.token(), null).status())
                .isEqualTo(404);
        UUID otherBranch =
                IdentityLifecycleProvidersPostgresTest.staffBranch(a.actor().tenant(), false);
        var switched =
                BranchContextProvidersPostgresTest.select(
                        IdentityLifecycleProvidersPostgresTest.AUTH.getFirst(),
                        a.token(),
                        otherBranch);
        UUID otherDevice = register(switched.data().path("accessToken").asText(), "Other branch");
        var spoof =
                BranchContextProvidersPostgresTest.call(
                        IdentityLifecycleProvidersPostgresTest.GATEWAY.getFirst(),
                        "POST",
                        PATH + "/" + otherDevice + "/bind",
                        a.token(),
                        null,
                        Map.of(
                                "X-Tenant-Id",
                                a.actor().tenant().toString(),
                                "X-Branch-Id",
                                otherBranch.toString(),
                                "X-User-Role",
                                "OWNER"));
        assertThat(spoof.status()).isEqualTo(404);
        assertThat(call("GET", "", a.token(), null).body().toString())
                .doesNotContain(otherDevice.toString());
    }

    @Test
    void deviceRevocationRejectsBoundAccessAndRefreshAcrossReplicasOnlyForThatDevice()
            throws Exception {
        var owner = BranchContextProvidersPostgresTest.owner();
        UUID first = register(owner.token(), "First"), second = register(owner.token(), "Second");
        var actor = cashier(owner, "CASHIER");
        var login =
                IdentityLifecycleProvidersPostgresTest.staffLogin(
                        IdentityLifecycleProvidersPostgresTest.AUTH.getFirst(),
                        actor.username(),
                        actor.pin(),
                        IdentityLifecycleProvidersPostgresTest.staffContext(
                                actor.tenant(), actor.branch()));
        assertThat(login.status()).isEqualTo(200);
        String access = login.body().path("data").path("accessToken").asText(),
                refresh = login.body().path("data").path("refreshToken").asText();
        IdentityLifecycleProvidersPostgresTest.CANARIES.add(access);
        IdentityLifecycleProvidersPostgresTest.CANARIES.add(refresh);
        String independent = token(cashier(owner, "CASHIER"));
        assertThat(call("POST", "/" + first + "/bind", access, null).status()).isEqualTo(200);
        assertThat(call("POST", "/" + second + "/bind", independent, null).status()).isEqualTo(200);
        assertThat(call("POST", "/" + first + "/revoke", owner.token(), null).status())
                .isEqualTo(200);
        for (int port :
                List.of(
                        IdentityLifecycleProvidersPostgresTest.AUTH.getLast(),
                        IdentityLifecycleProvidersPostgresTest.GATEWAY.getLast())) {
            assertThat(call(port, "GET", "/current", access, null).status()).isEqualTo(401);
            assertThat(call(port, "GET", "/current", independent, null).status()).isEqualTo(200);
        }
        assertThat(
                        BranchContextProvidersPostgresTest.call(
                                        IdentityLifecycleProvidersPostgresTest.AUTH.getLast(),
                                        "POST",
                                        "/api/v1/auth/staffs/refresh",
                                        null,
                                        Map.of("refreshToken", refresh),
                                        Map.of())
                                .status())
                .isEqualTo(401);
    }

    @Test
    void anonymousOtherRolesAndInvalidRegistrationNeverCreateDevices() throws Exception {
        var owner = BranchContextProvidersPostgresTest.owner();
        assertThat(call("GET", "", null, null).status()).isEqualTo(401);
        for (String role : List.of("WAITER", "KITCHEN", "STOREKEEPER")) {
            String token = token(cashier(owner, role));
            assertThat(call("GET", "", token, null).status()).isEqualTo(403);
            assertThat(
                            call(
                                            "POST",
                                            "",
                                            token,
                                            Map.of("operationId", UUID.randomUUID(), "label", "No"))
                                    .status())
                    .isEqualTo(403);
        }
        for (Object body :
                List.of(
                        Map.of(),
                        Map.of("operationId", "bad", "label", "POS"),
                        Map.of("operationId", UUID.randomUUID(), "label", " "))) {
            assertThat(call("POST", "", owner.token(), body).status()).isEqualTo(400);
        }
        assertThat(call("GET", "", owner.token(), null).data().size()).isZero();
    }

    @Test
    void concurrentBindHasOneStableFamilyDeviceAndNoDuplicateAudit() throws Exception {
        var owner = BranchContextProvidersPostgresTest.owner();
        UUID a = register(owner.token(), "A"), b = register(owner.token(), "B");
        String access = token(cashier(owner, "CASHIER"));
        try (var executor = Executors.newFixedThreadPool(2)) {
            var left = executor.submit(() -> call("POST", "/" + a + "/bind", access, null));
            var right = executor.submit(() -> call("POST", "/" + b + "/bind", access, null));
            assertThat(
                            List.of(
                                    left.get(20, TimeUnit.SECONDS).status(),
                                    right.get(20, TimeUnit.SECONDS).status()))
                    .containsExactlyInAnyOrder(200, 409);
        }
        UUID winner =
                UUID.fromString(
                        call("GET", "/current", access, null)
                                .data()
                                .path("device")
                                .path("deviceId")
                                .asText());
        assertThat(call("POST", "/" + winner + "/bind", access, null).status()).isEqualTo(200);
        var fixture = IdentityLifecycleProvidersPostgresTest.fixture;
        assertThat(
                        fixture.root.queryForObject(
                                "SELECT count(*) FROM "
                                        + fixture.schema
                                        + ".auth_pos_device_audit WHERE tenant_id=? AND"
                                        + " action='BIND'",
                                Long.class,
                                owner.actor().tenant()))
                .isEqualTo(1);
    }

    @Test
    void failedAuditRollsBackRegistrationAndSameOperationCanSafelyRetry() throws Exception {
        var owner = BranchContextProvidersPostgresTest.owner();
        var fixture = IdentityLifecycleProvidersPostgresTest.fixture;
        String schema = fixture.schema;
        fixture.root.execute(
                "CREATE FUNCTION "
                        + schema
                        + ".qa_pos_audit_fail() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE"
                        + " EXCEPTION 'owned QA audit failure'; END; $$");
        fixture.root.execute(
                "CREATE TRIGGER qa_pos_audit_fail BEFORE INSERT ON "
                        + schema
                        + ".auth_pos_device_audit FOR EACH ROW EXECUTE FUNCTION "
                        + schema
                        + ".qa_pos_audit_fail()");
        var body = Map.of("operationId", UUID.randomUUID(), "label", "Retry");
        try {
            assertThat(call("POST", "", owner.token(), body).status()).isEqualTo(500);
            assertThat(call("GET", "", owner.token(), null).data().size()).isZero();
        } finally {
            fixture.root.execute(
                    "DROP TRIGGER qa_pos_audit_fail ON " + schema + ".auth_pos_device_audit");
            fixture.root.execute("DROP FUNCTION " + schema + ".qa_pos_audit_fail()");
        }
        assertThat(call("POST", "", owner.token(), body).status()).isEqualTo(200);
    }

    @Test
    void nativeRlsAndImmutableBindingAuditProtectDeviceContext() throws Exception {
        var owner = BranchContextProvidersPostgresTest.owner();
        UUID id = register(owner.token(), "RLS");
        String access = token(cashier(owner, "CASHIER"));
        assertThat(
                        call(
                                        "POST",
                                        "/" + id.toString().toUpperCase(Locale.ROOT) + "/bind",
                                        access,
                                        null)
                                .status())
                .isEqualTo(200);
        var fixture = IdentityLifecycleProvidersPostgresTest.fixture;
        try (var connection = fixture.runtime.getDataSource().getConnection()) {
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.execute(
                        "SELECT set_config('app.tenant_id','" + UUID.randomUUID() + "',true)");
                statement.execute(
                        "SELECT set_config('app.branch_id','" + owner.actor().branch() + "',true)");
                for (String table : List.of("auth_pos_devices", "auth_pos_bindings",
                        "auth_pos_device_audit", "staff_refresh_sessions")) {
                    try (var rows = statement.executeQuery("SELECT count(*) FROM " + table)) {
                        assertThat(rows.next()).isTrue();
                        assertThat(rows.getLong(1)).as(table).isZero();
                    }
                }
            } finally {
                connection.rollback();
            }
        }
        for (String table : List.of("auth_pos_bindings", "auth_pos_device_audit")) {
            assertThatThrownBy(
                            () ->
                                    fixture.root.update(
                                            "DELETE FROM "
                                                    + fixture.schema
                                                    + "."
                                                    + table
                                                    + " WHERE device_id=?",
                                            id))
                    .hasMessageContaining("immutable");
        }
    }
}
