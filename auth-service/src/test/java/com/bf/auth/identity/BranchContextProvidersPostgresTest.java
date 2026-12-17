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

import com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.StaffActor;
import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jwt.SignedJWT;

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
import java.util.Map;
import java.util.HashMap;
import java.util.UUID;

/** Actual packaged Auth/Gateway replicas, restricted PostgreSQL runtime role; no auth doubles. */
@EnabledIfEnvironmentVariable(
        named = "AUTH_TEST_JDBC_URL",
        matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/auth_identity_test")
class BranchContextProvidersPostgresTest {
    record Reply(int status, JsonNode body) {
        JsonNode data() {
            return body.path("data");
        }
    }

    record Owner(StaffActor actor, String token) {}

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

    static Reply call(
            int port,
            String method,
            String path,
            String token,
            Object body,
            Map<String, String> headers)
            throws Exception {
        var request =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .timeout(Duration.ofSeconds(20));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        headers.forEach(request::header);
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        var response =
                HTTP.send(
                        request.method(
                                        method,
                                        body == null
                                                ? HttpRequest.BodyPublishers.noBody()
                                                : HttpRequest.BodyPublishers.ofString(
                                                        JSON.writeValueAsString(body)))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        JsonNode json = JSON.readTree(response.body());
        if (json.path("data").has("accessToken")) {
            CANARIES.add(json.path("data").path("accessToken").asText());
        }
        return new Reply(response.statusCode(), json);
    }

    static Reply list(int port, String token) throws Exception {
        return call(port, "GET", "/api/v1/auth/branches", token, null, Map.of());
    }

    static Reply select(int port, String token, UUID branch) throws Exception {
        return call(
                port,
                "POST",
                "/api/v1/auth/switch-branch",
                token,
                Map.of("branchId", branch),
                Map.of());
    }

    static Owner owner() throws Exception {
        UUID tenant = staffTenant(), branch = staffBranch(tenant, true);
        String name = "owner_" + UUID.randomUUID().toString().replace("-", "");
        var actor = staffActor(tenant, branch, name, "OwnerFixture!234", "OWNER");
        fixture.root.update(
                "update " + fixture.schema + ".tenants set owner_id=? where id=?",
                actor.user(),
                tenant);
        fixture.root.update(
                "update " + fixture.schema + ".users set email=? where id=?",
                name + "@example.invalid",
                actor.user());
        var login =
                call(
                        AUTH.getFirst(),
                        "POST",
                        "/api/v1/auth/login",
                        null,
                        Map.of("email", name + "@example.invalid", "password", actor.pin()),
                        Map.of());
        assertThat(login.status()).isEqualTo(200);
        return new Owner(actor, login.data().path("accessToken").asText());
    }

    private static void verifyTakeawayPolicy(Owner owner, UUID target, String token) throws Exception {
        String path = "/api/v1/auth/branches/current/takeaway-policy";
        int gateway = GATEWAY.getFirst();
        var body = new HashMap<String, Object>();
        body.put("branchId", target);
        body.put("takeawayEnabled", true);
        body.put("timezone", "Asia/Ho_Chi_Minh");
        body.put("businessDayStart", "05:30:00");
        body.put("queueStart", 5);
        body.put("queueLimit", 999);
        body.put("validFrom", "2026-01-01T00:00:00Z");
        body.put("validUntil", "2099-01-01T00:00:00Z");
        body.put("contactPolicyPublished", false);
        assertThat(call(gateway, "GET", path, token, null, Map.of()).status()).isEqualTo(404);
        var result = call(gateway, "PUT", path, token, body, Map.of());
        assertThat(result.status()).as("write branch policy").isEqualTo(200);
        assertThat(result.data().path("branchId").asText()).isEqualTo(target.toString());
        assertThat(call(gateway, "PUT", path, token, body, Map.of()).status()).isEqualTo(409);
        body.put("previousRevision", result.data().path("revision").asText());
        body.put("contactPolicyPublished", true);
        body.put("contactRetentionDays", 8);
        assertThat(call(gateway, "PUT", path, token, body, Map.of()).status()).isEqualTo(400);
        body.put("contactRetentionDays", 3);
        assertThat(call(gateway, "PUT", path, token, body, Map.of()).status()).isEqualTo(200);
        assertThat(call(AUTH.getLast(), "GET", path, token, null, Map.of()).data()
                .path("contactRetentionDays").asInt()).isEqualTo(3);
        body.put("branchId", owner.actor().branch());
        assertThat(call(gateway, "PUT", path, token, body, Map.of()).status()).isEqualTo(403);
        String receiver = "/internal/order/takeaway-policy";
        var headers = new HashMap<String, String>();
        headers.put("X-Tenant-Id", owner.actor().tenant().toString());
        headers.put("X-Branch-Id", target.toString());
        assertThat(call(AUTH.getLast(), "POST", receiver, null, Map.of(), headers).status()).isEqualTo(403);
        headers.put("X-Internal-Secret", IdentityLifecycleProvidersPostgresTest.orderBranchCredential);
        var policy = call(AUTH.getLast(), "POST", receiver, null, Map.of(), headers);
        assertThat(policy.status()).isEqualTo(200);
        assertThat(policy.data().path("queueStart").asInt()).isEqualTo(5);
        headers.put("X-Branch-Id", owner.actor().branch().toString());
        assertThat(call(AUTH.getLast(), "POST", receiver, null, Map.of(), headers).status()).isEqualTo(404);
    }

    static String staffToken(StaffActor actor) throws Exception {
        var login =
                staffLogin(
                        AUTH.getFirst(),
                        actor.username(),
                        actor.pin(),
                        staffContext(actor.tenant(), actor.branch()));
        assertThat(login.status()).isEqualTo(200);
        String token = login.body().path("data").path("accessToken").asText();
        CANARIES.add(token);
        return token;
    }

    @Test
    void ownerListsOnlyActiveCurrentTenantBranchesAndSwitchesAcrossReplicas() throws Exception {
        var owner = owner();
        var request = Map.of("branchCode", "annex", "name", "Annex");
        var created = call(
                GATEWAY.getFirst(), "POST", "/api/v1/auth/branches", owner.token(), request, Map.of());
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.data().path("branchCode").asText()).isEqualTo("ANNEX");
        UUID target = UUID.fromString(created.data().path("branchId").asText());
        var duplicate = call(
                GATEWAY.getLast(), "POST", "/api/v1/auth/branches", owner.token(), request, Map.of());
        assertThat(duplicate.status()).isEqualTo(409);
        assertThat(duplicate.body().path("errors").path("reason").asText()).isEqualTo("BRANCH_CODE_ALREADY_EXISTS");
        var overflow = call(GATEWAY.getLast(), "POST", "/api/v1/auth/branches", owner.token(),
                Map.of("branchCode", "third", "name", "Third"), Map.of());
        assertThat(overflow.status()).isEqualTo(409);
        assertThat(overflow.body().path("errors").path("reason").asText()).isEqualTo("BRANCH_PLAN_LIMIT_REACHED");
        var foreignOwner = owner();
        UUID foreign = foreignOwner.actor().branch();
        UUID inactive = staffBranch(owner.actor().tenant(), false);
        var foreignBranches = list(GATEWAY.getLast(), foreignOwner.token());
        assertThat(foreignBranches.status()).isEqualTo(200);
        assertThat(foreignBranches.data().path("branches")).hasSize(1);
        assertThat(foreignBranches.data().toString()).doesNotContain(target.toString());
        fixture.root.update(
                "update " + fixture.schema + ".branches set status='INACTIVE' where id=?",
                inactive);
        for (int port : List.of(AUTH.getFirst(), GATEWAY.getLast())) {
            var result = list(port, owner.token());
            assertThat(result.status()).isEqualTo(200);
            assertThat(result.data().path("branches")).hasSize(2);
            assertThat(result.data().path("canSwitch").asBoolean()).isTrue();
            assertThat(result.body().toString())
                    .doesNotContain(foreign.toString(), inactive.toString());
        }
        var switched = select(GATEWAY.getFirst(), owner.token(), target);
        assertThat(switched.status()).isEqualTo(200);
        assertThat(switched.data().path("expiresIn").asLong()).isEqualTo(900);
        assertThat(switched.data().has("refreshToken")).isFalse();
        String token = switched.data().path("accessToken").asText();
        var claims = SignedJWT.parse(token).getJWTClaimsSet();
        assertThat(claims.getStringClaim("branch_id")).isEqualTo(target.toString());
        assertThat(claims.getStringClaim("tenant_id")).isEqualTo(owner.actor().tenant().toString());
        assertThat(claims.getSubject()).isEqualTo(owner.actor().user().toString());
        verifyTakeawayPolicy(owner, target, token);
        String path = "/api/v1/auth/branches/current/takeaway-policy";
        var invisible = call(AUTH.getFirst(), "GET", path, foreignOwner.token(), null, Map.of());
        assertThat(invisible.status()).isEqualTo(404);
        assertThat(invisible.body().toString()).doesNotContain(target.toString());
        var permissions = "/api/v1/auth/role-permissions";
        var baseline = call(AUTH.getFirst(), "GET", permissions, foreignOwner.token(), null, Map.of());
        assertThat(baseline.status()).isEqualTo(200);
        assertThat(baseline.data().path("tenantId").asText()).isEqualTo(foreignOwner.actor().tenant().toString());
        var change = Map.of("role", "CASHIER", "permission", "CANCEL_ITEM", "allowed", false);
        var updated = call(AUTH.getLast(), "PUT", permissions, token, change, Map.of());
        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.data().path("tenantId").asText()).isEqualTo(owner.actor().tenant().toString());
        assertThat(updated.data().path("settings")).isNotEqualTo(baseline.data().path("settings"));
        var unaffected = call(AUTH.getLast(), "GET", permissions, foreignOwner.token(), null, Map.of());
        assertThat(unaffected.status()).isEqualTo(200);
        assertThat(unaffected.data()).isEqualTo(baseline.data());
        assertThat(list(AUTH.getLast(), token).data().path("currentBranchId").asText())
                .isEqualTo(target.toString());
        assertThat(
                        fixture.root.queryForObject(
                                "select branch_id from " + fixture.schema + ".users where id=?",
                                UUID.class,
                                owner.actor().user()))
                .isEqualTo(owner.actor().branch());
    }

    @Test
    void staffListsOnlyAssignedActiveBranchAndCannotSwitch() throws Exception {
        for (String role : List.of("MANAGER", "STOREKEEPER")) {
            UUID tenant = staffTenant(),
                    assigned = staffBranch(tenant, true),
                    other = staffBranch(tenant, false);
            var actor =
                    staffActor(
                            tenant,
                            assigned,
                            "staff_"
                                    + UUID.randomUUID()
                                            .toString()
                                            .replace("-", "")
                                            .substring(0, 12),
                            "MANAGER".equals(role) ? "123456" : "1234",
                            role);
            String token = staffToken(actor);
            var result = list(GATEWAY.getFirst(), token);
            assertThat(result.status()).isEqualTo(200);
            assertThat(result.data().path("branches")).hasSize(1);
            assertThat(result.data().path("canSwitch").asBoolean()).isFalse();
            assertThat(result.data().path("currentBranchId").asText())
                    .isEqualTo(assigned.toString());
            assertThat(select(AUTH.getLast(), token, other).status()).isEqualTo(403);
            var create = call(
                    GATEWAY.getFirst(),
                    "POST",
                    "/api/v1/auth/branches",
                    token,
                    Map.of("branchCode", "denied", "name", "Denied"),
                    Map.of());
            assertThat(create.status()).isEqualTo(403);
        }
    }

    @Test
    void foreignInactiveAndUnknownTargetsHaveSameGeneric404() throws Exception {
        var owner = owner();
        UUID foreign = staffBranch(staffTenant(), true),
                inactive = staffBranch(owner.actor().tenant(), false);
        fixture.root.update(
                "update " + fixture.schema + ".branches set status='INACTIVE' where id=?",
                inactive);
        for (UUID target : List.of(foreign, inactive, UUID.randomUUID())) {
            var response = select(AUTH.getLast(), owner.token(), target);
            assertThat(response.status()).isEqualTo(404);
            assertThat(response.body().toString())
                    .contains("BRANCH_NOT_AVAILABLE")
                    .doesNotContain(target.toString());
        }
    }

    @Test
    void gatewayIgnoresForgedBranchAndTenantHeaders() throws Exception {
        var owner = owner();
        UUID foreign = staffBranch(staffTenant(), true);
        var result =
                call(
                        GATEWAY.getLast(),
                        "GET",
                        "/api/v1/auth/branches",
                        owner.token(),
                        null,
                        Map.of(
                                "X-Branch-Id",
                                foreign.toString(),
                                "X-Tenant-Id",
                                UUID.randomUUID().toString(),
                                "X-User-Role",
                                "SUPER_ADMIN"));
        assertThat(result.status()).isEqualTo(200);
        assertThat(result.data().path("tenantId").asText())
                .isEqualTo(owner.actor().tenant().toString());
        assertThat(result.data().path("currentBranchId").asText())
                .isEqualTo(owner.actor().branch().toString());
    }

    @Test
    void revokedCredentialCannotListOrMintReplacementToken() throws Exception {
        var owner = owner();
        var logout =
                call(AUTH.getLast(), "POST", "/api/v1/auth/logout", owner.token(), null, Map.of());
        assertThat(logout.status()).isEqualTo(200);
        assertThat(list(AUTH.getFirst(), owner.token()).status()).isEqualTo(401);
        assertThat(select(GATEWAY.getLast(), owner.token(), owner.actor().branch()).status())
                .isEqualTo(401);
    }

    @Test
    void disabledActorAndSuspendedTenantFailClosed() throws Exception {
        var owner = owner();
        fixture.root.update(
                "update " + fixture.schema + ".users set status='INACTIVE' where id=?",
                owner.actor().user());
        assertThat(list(AUTH.getLast(), owner.token()).status()).isIn(401, 403);
        var second = owner();
        fixture.root.update(
                "update " + fixture.schema + ".tenants set status='SUSPENDED' where id=?",
                second.actor().tenant());
        assertThat(select(AUTH.getFirst(), second.token(), second.actor().branch()).status())
                .isIn(401, 403);
    }

    @Test
    void staleStaffAssignmentCannotExposeAnotherBranch() throws Exception {
        var staff = staffActor();
        String token = staffToken(staff);
        UUID other = staffBranch(staff.tenant(), false);
        fixture.root.update(
                "update " + fixture.schema + ".users set branch_id=? where id=?",
                other,
                staff.user());
        assertThat(list(AUTH.getLast(), token).status()).isEqualTo(401);
    }

    @Test
    void noAssignedBranchReturnsRecoverableEmptyListWithoutGrant() throws Exception {
        UUID tenant = staffTenant();
        staffBranch(tenant, true); // Existing staff login requires a resolved working branch.
        var actor =
                staffActor(
                        tenant,
                        null,
                        "unassigned_"
                                + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                        "1234",
                        "STOREKEEPER");
        String token = staffToken(actor);
        var result = list(AUTH.getLast(), token);
        assertThat(result.status()).isEqualTo(200);
        assertThat(result.data().path("branches")).isEmpty();
        assertThat(result.data().path("currentBranchId").isNull()).isTrue();
        assertThat(result.data().path("canSwitch").asBoolean()).isFalse();
    }

    @Test
    void ownerLosingTenantOwnershipCannotListOrSwitch() throws Exception {
        var owner = owner();
        fixture.root.update(
                "update " + fixture.schema + ".tenants set owner_id=null where id=?",
                owner.actor().tenant());
        assertThat(list(AUTH.getLast(), owner.token()).status()).isEqualTo(403);
        assertThat(select(AUTH.getFirst(), owner.token(), owner.actor().branch()).status())
                .isEqualTo(403);
    }

    @Test
    void platformAndSupportCredentialsCannotAccessBranchContext() throws Exception {
        String admin =
                PlatformTenantProvidersPostgresTest.access(
                        IdentityLifecycleProvidersPostgresTest.admin(true));
        var owner = owner();
        var support =
                PlatformTenantProvidersPostgresTest.call(
                        AUTH.getFirst(),
                        "POST",
                        "/api/v1/platform/tenants/" + owner.actor().tenant() + "/support-access",
                        admin,
                        Map.of(
                                "ticketNumber",
                                "QA-BRANCH",
                                "reason",
                                "Owned fixture",
                                "durationMinutes",
                                15,
                                "consentBasis",
                                "TOS-8.2",
                                "consentVerified",
                                true));
        assertThat(support.status()).isEqualTo(201);
        String token = support.data().path("accessToken").asText();
        CANARIES.add(token);
        for (String credential : List.of(admin, token)) {
            assertThat(list(AUTH.getLast(), credential).status()).isEqualTo(403);
            assertThat(select(GATEWAY.getLast(), credential, owner.actor().branch()).status())
                    .isEqualTo(403);
        }
    }

    @Test
    void invalidBodyAndMissingCredentialAreRejected() throws Exception {
        var owner = owner();
        for (Object body : List.of(Map.of(), Map.of("branchId", "not-a-uuid"))) {
            assertThat(
                            call(
                                            AUTH.getLast(),
                                            "POST",
                                            "/api/v1/auth/switch-branch",
                                            owner.token(),
                                            body,
                                            Map.of())
                                    .status())
                    .isEqualTo(400);
        }
        assertThat(list(AUTH.getLast(), null).status()).isEqualTo(401);
    }

    @Test
    void ownerCurrentOwnedTenantOverridesHomeTenantAndAssignment() throws Exception {
        var owner = owner();
        UUID tenant = staffTenant(),
                branch = staffBranch(tenant, true),
                selected = staffBranch(tenant, false);
        fixture.root.update(
                "update " + fixture.schema + ".tenants set owner_id=? where id=?",
                owner.actor().user(),
                tenant);
        var switched =
                call(
                        AUTH.getFirst(),
                        "POST",
                        "/api/v1/auth/switch-tenant",
                        owner.token(),
                        Map.of("tenantId", tenant),
                        Map.of());
        assertThat(switched.status()).isEqualTo(200);
        String token = switched.data().path("accessToken").asText();
        var listed = list(GATEWAY.getLast(), token);
        assertThat(listed.status()).isEqualTo(200);
        assertThat(listed.data().path("tenantId").asText()).isEqualTo(tenant.toString());
        assertThat(listed.data().path("branches")).hasSize(2);
        assertThat(listed.body().toString()).doesNotContain(owner.actor().branch().toString());
        var result = select(AUTH.getLast(), token, selected);
        assertThat(result.status()).isEqualTo(200);
        var claims = SignedJWT.parse(result.data().path("accessToken").asText()).getJWTClaimsSet();
        assertThat(claims.getStringClaim("tenant_id")).isEqualTo(tenant.toString());
        assertThat(claims.getStringClaim("branch_id")).isEqualTo(selected.toString());
        assertThat(select(AUTH.getFirst(), token, owner.actor().branch()).status()).isEqualTo(404);
        assertThat(branch).isNotEqualTo(owner.actor().branch());
    }
}
