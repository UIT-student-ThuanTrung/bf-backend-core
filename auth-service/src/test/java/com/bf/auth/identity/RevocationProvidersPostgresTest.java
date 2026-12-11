package com.bf.auth.identity;

import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.ACCESS_CREDENTIALS;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.AUTH;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.CANARIES;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.GATEWAY;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.HTTP;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.JSON;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.PROCESSES;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.accessGrants;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.docker;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.fixture;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.internal;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.mfaKeys;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.output;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.ownedContainer;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.port;
import static com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest.startBinary;

import static org.assertj.core.api.Assertions.assertThat;

import com.bf.auth.service.AccessRevocationStore;
import com.bf.auth.service.AccessVerificationService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.net.Socket;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

@EnabledIfEnvironmentVariable(
        named = "AUTH_TEST_JDBC_URL",
        matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/auth_identity_test")
class RevocationProvidersPostgresTest {
    static AccessRevocationStore store;
    static RSAPrivateKey signingKey;
    static int recipe, table;
    static final List<String> consumerSchemas = new ArrayList<>();

    record Actor(UUID id, UUID tenant, UUID branch) {}

    record Result(int status, JsonNode json) {}

    @BeforeAll
    static void startProviders() throws Exception {
        IdentityLifecycleProvidersPostgresTest.start();
        store = new AccessRevocationStore(fixture.runtime);
        String pem =
                Files.readString(Path.of(System.getenv("AUTH_TEST_SECRET_DIR"), "qa-private.pem"))
                        .replace("-----BEGIN PRIVATE KEY-----", "")
                        .replace("-----END PRIVATE KEY-----", "")
                        .replaceAll("\\s", "");
        signingKey =
                (RSAPrivateKey)
                        KeyFactory.getInstance("RSA")
                                .generatePrivate(
                                        new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)));
        try {
            recipe = port();
            table = port();
            startConsumer("recipe-service", recipe, "recipe");
            startConsumer("table-service", table, "table");
            for (var entry :
                    Map.of("auth", AUTH.getFirst(), "gateway", GATEWAY.getFirst(), "recipe", recipe)
                            .entrySet()) {
                var document =
                        HTTP.send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        "http://127.0.0.1:"
                                                                + entry.getValue()
                                                                + "/v3/api-docs"))
                                        .timeout(Duration.ofSeconds(5))
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                assertThat(document.statusCode()).isEqualTo(200);
                Files.writeString(
                        output.resolve(entry.getKey() + "-openapi.json"), document.body());
            }
        } catch (Throwable failure) {
            stopProviders();
            throw failure;
        }
    }

    static void startConsumer(String module, int port, String suffix) throws Exception {
        String schema = fixture.schema + "_" + suffix;
        consumerSchemas.add(schema);
        fixture.root.execute("create schema " + schema);
        fixture.root.execute("grant all on schema " + schema + " to " + fixture.role);
        var env = new HashMap<String, String>();
        env.put("SPRING_DATASOURCE_URL", fixture.url + "?currentSchema=" + schema);
        env.put("SPRING_DATASOURCE_USERNAME", fixture.role);
        env.put("SPRING_DATASOURCE_PASSWORD", fixture.password);
        // QA must start from tracked configuration, never an ignored developer import.
        env.put("SPRING_CONFIG_IMPORT", "");
        if (module.equals("recipe-service")) {
            env.put("RECIPE_INVENTORY_SECRET", internal);
        }
        env.put("SPRING_JPA_HIBERNATE_DDL_AUTO", "create");
        env.put(
                "SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI",
                "http://127.0.0.1:" + AUTH.getFirst() + "/.well-known/jwks.json");
        env.put("TABLE_WEBSOCKET_JWT_ISSUER", "bf-auth-service");
        env.put("TABLE_WEBSOCKET_JWT_AUDIENCE", "bf-table-ws");
        env.put(
                "TABLE_WEBSOCKET_JWT_JWK_SET_URI",
                "http://127.0.0.1:" + AUTH.getFirst() + "/.well-known/jwks.json");
        env.put(
                "ACCESS_VERIFY_URI",
                "http://127.0.0.1:" + AUTH.getFirst() + "/internal/auth/v1/access-verify");
        startBinary(module, port, env);
    }

    @BeforeEach
    void refreshTrust() throws Exception {
        accessGrants();
        Actor admin = actor(true), tenant = actor(false);
        String token = jwt(admin);
        for (int port :
                List.of(AUTH.getFirst(), AUTH.getLast(), GATEWAY.getFirst(), GATEWAY.getLast())) {
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            int denied = 0, timeouts = 0;
            while (true) {
                int status;
                try {
                    status = call(port, "GET", resource(tenant), token, null).status();
                } catch (HttpTimeoutException coldRoute) {
                    timeouts++;
                    assertThat(System.nanoTime())
                            .as(
                                    "protected readiness including transport timeout bounded to ten"
                                            + " seconds")
                            .isLessThan(until);
                    continue;
                }
                if (status == 200) {
                    break;
                }
                assertThat(status).as("protected readiness must only fail closed").isEqualTo(503);
                denied++;
                assertThat(System.nanoTime())
                        .as("protected readiness bounded to ten seconds")
                        .isLessThan(until);
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(50));
            }
            Files.writeString(
                    output.resolve("readiness.log"),
                    "port="
                            + port
                            + " denied503="
                            + denied
                            + " transportTimeouts="
                            + timeouts
                            + "\n",
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        }
    }

    @AfterAll
    static void stopProviders() throws Exception {
        if (fixture != null) {
            for (String schema : consumerSchemas) {
                fixture.root.execute("drop schema if exists " + schema + " cascade");
            }
        }
        IdentityLifecycleProvidersPostgresTest.stop();
    }

    Actor actor(boolean admin) {
        UUID tenant = null, branch = null, id = UUID.randomUUID();
        if (!admin) {
            tenant = UUID.randomUUID();
            branch = UUID.randomUUID();
            fixture.root.update(
                    "insert into "
                            + fixture.schema
                            + ".tenants(id,tenant_code,tenant_name) values (?,?,'Owned QA')",
                    tenant,
                    tenant.toString());
            fixture.root.update(
                    "insert into "
                            + fixture.schema
                            + ".branches(id,tenant_id,branch_code,name,is_default) values"
                            + " (?,?,'QA','QA',true)",
                    branch,
                    tenant);
        }
        fixture.root.update(
                "insert into "
                        + fixture.schema
                        + ".users(id,tenant_id,username,email,full_name,status,role_code) values"
                        + " (?,?,?,?,?,'ACTIVE',?)",
                id,
                tenant,
                "qa" + id,
                "qa" + id + "@example.invalid",
                "QA",
                admin ? "SUPER_ADMIN" : "OWNER");
        return new Actor(id, tenant, branch);
    }

    String jwt(Actor actor) throws Exception {
        return jwt(actor, null, Map.of());
    }

    String jwt(Actor actor, UUID session, Map<String, Object> overrides) throws Exception {
        var snapshot = store.issuance(actor.id(), actor.tenant());
        Instant expiry = snapshot.now().plusSeconds(600);
        var claims =
                new JWTClaimsSet.Builder()
                        .issuer("bf-auth-service")
                        .subject(actor.id().toString())
                        .jwtID(UUID.randomUUID().toString())
                        .issueTime(Date.from(snapshot.now()))
                        .expirationTime(Date.from(expiry))
                        .claim("access_version", 1L)
                        .claim("security_revision", snapshot.userRevision())
                        .claim("tenant_revision", snapshot.tenantRevision())
                        .claim(
                                "access_profile",
                                session != null
                                        ? "SUPPORT"
                                        : actor.tenant() == null ? "ADMIN" : "STAFF")
                        .claim(
                                "role",
                                session != null || actor.tenant() == null
                                        ? "SUPER_ADMIN"
                                        : "OWNER");
        if (actor.tenant() != null) {
            claims.claim("tenant_id", actor.tenant().toString())
                    .claim("branch_id", actor.branch().toString())
                    .audience("bf-table-ws");
        }
        if (actor.tenant() == null || session != null) {
            claims.claim("is_platform_admin", true);
        }
        if (session != null) {
            claims.claim("is_support_access", true).claim("support_session_id", session.toString());
        }
        overrides.forEach(claims::claim);
        var signed =
                new SignedJWT(
                        new JWSHeader.Builder(JWSAlgorithm.RS256)
                                .keyID("bf-auth-key-v1")
                                .type(JOSEObjectType.JWT)
                                .build(),
                        claims.build());
        signed.sign(new RSASSASigner(signingKey));
        String token = signed.serialize();
        CANARIES.add(token);
        return token;
    }

    Result call(int port, String method, String path, String bearer, Map<String, ?> body)
            throws Exception {
        var request =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .timeout(Duration.ofSeconds(3));
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        String payload = body == null ? "" : JSON.writeValueAsString(body);
        request.header("Content-Type", "application/json")
                .method(
                        method,
                        payload.isEmpty()
                                ? HttpRequest.BodyPublishers.noBody()
                                : HttpRequest.BodyPublishers.ofString(payload));
        var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        JsonNode parsed =
                response.body().isBlank()
                        ? JSON.createObjectNode()
                        : JSON.readTree(response.body());
        if (parsed.path("data").path("accessToken").isTextual()) {
            CANARIES.add(parsed.path("data").path("accessToken").asText());
        }
        return new Result(response.statusCode(), parsed);
    }

    String resource(Actor tenant) {
        return "/api/v1/platform/tenants/" + tenant.tenant();
    }

    String support(Actor admin, Actor tenant) throws Exception {
        var response =
                call(
                        AUTH.getFirst(),
                        "POST",
                        resource(tenant) + "/support-access",
                        jwt(admin),
                        Map.of(
                                "ticketNumber",
                                "QA-REVOCATION",
                                "reason",
                                "Owned isolated acceptance",
                                "consentVerified",
                                true,
                                "durationMinutes",
                                15));
        assertThat(response.status()).isEqualTo(201);
        return response.json().path("data").path("accessToken").asText();
    }

    UUID session(String token) throws Exception {
        return UUID.fromString(
                SignedJWT.parse(token).getJWTClaimsSet().getStringClaim("support_session_id"));
    }

    void revokeUser(Actor actor) {
        fixture.transactions().executeWithoutResult(s -> store.revokeUser(actor.id()));
    }

    @Test
    void logoutIsEnforcedAcrossActualReplicas() throws Exception {
        Actor admin = actor(true), tenant = actor(false);
        String token = jwt(admin);
        assertThat(call(GATEWAY.getFirst(), "GET", resource(tenant), token, null).status())
                .isEqualTo(200);
        assertThat(call(AUTH.getFirst(), "POST", "/api/v1/auth/logout", token, null).status())
                .isEqualTo(200);
        for (int port :
                List.of(AUTH.getFirst(), AUTH.getLast(), GATEWAY.getFirst(), GATEWAY.getLast())) {
            assertThat(call(port, "GET", resource(tenant), token, null).status()).isEqualTo(401);
        }
    }

    @Test
    void lostLogoutAcknowledgmentHasOneEffectAndSafeRetry() throws Exception {
        Actor admin = actor(true), tenant = actor(false);
        String token = jwt(admin);
        int before =
                fixture.root.queryForObject(
                        "select count(*) from " + fixture.schema + ".auth_access_revocation_events",
                        Integer.class);
        String key =
                AccessVerificationService.digest(
                        "bf-auth-service\n" + SignedJWT.parse(token).getJWTClaimsSet().getJWTID());
        try (var socket = new Socket("127.0.0.1", AUTH.getFirst())) {
            String request =
                    "POST /api/v1/auth/logout HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer "
                            + token
                            + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (!store.tombstoned(key) && System.nanoTime() < until) {
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
            }
            assertThat(store.tombstoned(key)).isTrue();
            // Intentionally close without reading the successful response acknowledgment.
        }
        assertThat(call(AUTH.getLast(), "POST", "/api/v1/auth/logout", token, null).status())
                .isEqualTo(200);
        assertThat(
                        fixture.root.queryForObject(
                                "select count(*) from "
                                        + fixture.schema
                                        + ".auth_access_revocation_events",
                                Integer.class))
                .isEqualTo(before + 1);
        assertThat(call(AUTH.getLast(), "GET", resource(tenant), token, null).status())
                .isEqualTo(401);
        assertThat(call(AUTH.getFirst(), "POST", "/api/v1/auth/logout", null, null).status())
                .isEqualTo(401);
    }

    @Test
    void userAndTenantRevocationStayIsolated() throws Exception {
        Actor admin = actor(true), other = actor(true), tenant = actor(false);
        String a = jwt(admin), b = jwt(other);
        revokeUser(admin);
        assertThat(call(AUTH.getLast(), "GET", resource(tenant), a, null).status()).isEqualTo(401);
        assertThat(call(AUTH.getLast(), "GET", resource(tenant), b, null).status()).isEqualTo(200);
        // Model issuance racing with a security mutation: a fresh epoch alone must
        // never legitimize stale role/tenant claims copied from an earlier entity.
        String probe = "/api/v1/auth/qip-revocation-role-probe";
        Actor staff = actor(false);
        fixture.root.update(
                "update " + fixture.schema + ".users set role_code='CASHIER' where id=?",
                staff.id());
        assertThat(call(AUTH.getLast(), "GET", probe, jwt(staff), null).status()).isEqualTo(401);
        assertThat(
                        call(
                                        AUTH.getLast(),
                                        "GET",
                                        probe,
                                        jwt(staff, null, Map.of("role", "CASHIER")),
                                        null)
                                .status())
                .isEqualTo(404);
        Actor moved = actor(false);
        fixture.root.update(
                "update " + fixture.schema + ".users set tenant_id=? where id=?",
                tenant.tenant(),
                moved.id());
        assertThat(call(AUTH.getLast(), "GET", probe, jwt(moved), null).status()).isEqualTo(401);
        assertThat(
                        call(
                                        AUTH.getLast(),
                                        "GET",
                                        probe,
                                        jwt(
                                                new Actor(
                                                        moved.id(),
                                                        tenant.tenant(),
                                                        tenant.branch())),
                                        null)
                                .status())
                .isEqualTo(404);
        Actor demoted = actor(true);
        fixture.root.update(
                "update " + fixture.schema + ".users set role_code='OWNER' where id=?",
                demoted.id());
        assertThat(call(AUTH.getLast(), "GET", resource(tenant), jwt(demoted), null).status())
                .isEqualTo(401);
    }

    @Test
    void tenantUnlockDoesNotResurrectOldJwt() throws Exception {
        Actor admin = actor(true), tenant = actor(false), otherTenant = actor(false);
        String ordinary = jwt(admin),
                support = support(admin, tenant),
                unaffected = support(admin, otherTenant);
        var preview =
                call(
                        AUTH.getFirst(),
                        "POST",
                        resource(tenant) + "/prepare-lock",
                        ordinary,
                        Map.of("status", "SUSPENDED", "reason", "Owned isolated QA lock"));
        assertThat(preview.status()).isEqualTo(200);
        String lockProof = preview.json().path("data").path("lockProof").asText();
        CANARIES.add(lockProof);
        var lock =
                Map.of(
                        "status",
                        "SUSPENDED",
                        "reason",
                        "Owned isolated QA lock",
                        "lockProof",
                        lockProof);
        assertThat(
                        call(AUTH.getFirst(), "PUT", resource(tenant) + "/status", ordinary, lock)
                                .status())
                .isEqualTo(200);
        int audits =
                fixture.root.queryForObject(
                        "select count(*) from "
                                + fixture.schema
                                + ".platform_audit_logs where target_tenant_id=? and"
                                + " action='TENANT_LOCK'",
                        Integer.class,
                        tenant.tenant());
        assertThat(
                        call(AUTH.getLast(), "PUT", resource(tenant) + "/status", ordinary, lock)
                                .status())
                .isEqualTo(200);
        assertThat(
                        fixture.root.queryForObject(
                                "select count(*) from "
                                        + fixture.schema
                                        + ".platform_audit_logs where target_tenant_id=? and"
                                        + " action='TENANT_LOCK'",
                                Integer.class,
                                tenant.tenant()))
                .isEqualTo(audits);
        assertThat(call(AUTH.getLast(), "GET", resource(otherTenant), unaffected, null).status())
                .isEqualTo(200);
        assertThat(call(AUTH.getFirst(), "GET", resource(tenant), support, null).status())
                .isIn(401, 403);
        assertThat(
                        call(
                                        AUTH.getLast(),
                                        "PUT",
                                        resource(tenant) + "/status",
                                        ordinary,
                                        Map.of(
                                                "status",
                                                "ACTIVE",
                                                "reason",
                                                "Owned isolated QA unlock"))
                                .status())
                .isEqualTo(200);
        assertThat(call(AUTH.getLast(), "GET", resource(tenant), support, null).status())
                .isEqualTo(401);
        assertThat(call(GATEWAY.getLast(), "GET", resource(otherTenant), unaffected, null).status())
                .isEqualTo(200);
    }

    @Test
    void redisOutageCannotResurrectRevokedJwt() throws Exception {
        Actor admin = actor(true), tenant = actor(false);
        String token = jwt(admin);
        call(AUTH.getFirst(), "POST", "/api/v1/auth/logout", token, null);
        String duringOutage = jwt(admin);
        String redis = ownedContainer("REDIS");
        docker(List.of("pause", redis));
        try {
            assertThat(
                            call(AUTH.getLast(), "POST", "/api/v1/auth/logout", duringOutage, null)
                                    .status())
                    .isEqualTo(200);
            assertThat(
                            call(GATEWAY.getLast(), "GET", resource(tenant), duringOutage, null)
                                    .status())
                    .isEqualTo(401);
            assertThat(call(GATEWAY.getLast(), "GET", resource(tenant), token, null).status())
                    .isEqualTo(401);
        } finally {
            docker(List.of("unpause", redis));
        }
        assertThat(call(GATEWAY.getFirst(), "GET", resource(tenant), token, null).status())
                .isEqualTo(401);
    }

    @Test
    void databaseOutageFailsClosedAndRecoveryKeepsRevocation() throws Exception {
        Actor admin = actor(true), tenant = actor(false);
        String active = jwt(admin), revoked = jwt(admin);
        call(AUTH.getFirst(), "POST", "/api/v1/auth/logout", revoked, null);
        String pg = ownedContainer("PG");
        docker(List.of("pause", pg));
        try {
            assertThat(call(AUTH.getLast(), "GET", resource(tenant), active, null).status())
                    .isEqualTo(503);
            assertThat(call(AUTH.getFirst(), "POST", "/api/v1/auth/logout", active, null).status())
                    .isEqualTo(503);
        } finally {
            docker(List.of("unpause", pg));
        }
        assertThat(call(AUTH.getLast(), "GET", resource(tenant), revoked, null).status())
                .isEqualTo(401);
    }

    @Test
    void supportRevokeIsExactAndOrdinaryAdminSurvives() throws Exception {
        Actor admin = actor(true), tenant = actor(false);
        String ordinary = jwt(admin), a = support(admin, tenant), b = support(admin, tenant);
        assertThat(call(GATEWAY.getFirst(), "GET", resource(tenant), a, null).status())
                .isEqualTo(200);
        Actor otherTenant = actor(false);
        assertThat(
                        call(
                                        AUTH.getFirst(),
                                        "DELETE",
                                        resource(otherTenant) + "/support-sessions/" + session(a),
                                        ordinary,
                                        null)
                                .status())
                .isEqualTo(404);
        assertThat(call(AUTH.getLast(), "GET", resource(tenant), a, null).status()).isEqualTo(200);
        assertThat(
                        call(
                                        AUTH.getFirst(),
                                        "DELETE",
                                        "/api/v1/platform/tenants/support-sessions/" + session(a),
                                        ordinary,
                                        null)
                                .status())
                .isEqualTo(200);
        assertThat(
                        call(
                                        AUTH.getLast(),
                                        "DELETE",
                                        "/api/v1/platform/tenants/support-sessions/" + session(a),
                                        ordinary,
                                        null)
                                .status())
                .isEqualTo(200);
        assertThat(
                        fixture.root.queryForObject(
                                "select count(*) from "
                                        + fixture.schema
                                        + ".platform_audit_logs where"
                                        + " action='SUPPORT_ACCESS_REVOKED' and"
                                        + " details->>'sessionId'=?",
                                Integer.class,
                                session(a).toString()))
                .isEqualTo(1);
        for (int port : List.of(AUTH.getLast(), GATEWAY.getLast())) {
            assertThat(call(port, "GET", resource(tenant), a, null).status()).isEqualTo(401);
        }
        assertThat(call(AUTH.getLast(), "GET", resource(tenant), b, null).status()).isEqualTo(200);
        assertThat(call(AUTH.getLast(), "GET", resource(tenant), ordinary, null).status())
                .isEqualTo(200);
    }

    @Test
    void supportInvalidBindingsAndEscalationAreDenied() throws Exception {
        Actor admin = actor(true), tenant = actor(false), other = actor(false);
        String token = support(admin, tenant);
        assertThat(call(AUTH.getFirst(), "GET", "/api/v1/platform/tenants", token, null).status())
                .isEqualTo(403);
        assertThat(call(AUTH.getLast(), "GET", resource(other), token, null).status())
                .isEqualTo(403);
        assertThat(
                        call(
                                        AUTH.getFirst(),
                                        "POST",
                                        resource(other) + "/support-access",
                                        token,
                                        Map.of(
                                                "ticketNumber",
                                                "QA",
                                                "reason",
                                                "QA",
                                                "consentVerified",
                                                true))
                                .status())
                .isEqualTo(403);
        Actor bound = new Actor(admin.id(), tenant.tenant(), tenant.branch());
        for (Map<String, Object> override :
                List.of(
                        Map.<String, Object>of("support_session_id", UUID.randomUUID().toString()),
                        Map.<String, Object>of("support_session_id", "malformed"),
                        Map.<String, Object>of("access_version", 0))) {
            assertThat(
                            call(
                                            AUTH.getFirst(),
                                            "GET",
                                            resource(tenant),
                                            jwt(bound, session(token), override),
                                            null)
                                    .status())
                    .isEqualTo(401);
        }
        var missing = new HashMap<String, Object>();
        missing.put("support_session_id", null);
        assertThat(
                        call(
                                        AUTH.getLast(),
                                        "GET",
                                        resource(tenant),
                                        jwt(bound, session(token), missing),
                                        null)
                                .status())
                .isEqualTo(401);
        Actor otherAdmin = actor(true);
        assertThat(
                        call(
                                        AUTH.getLast(),
                                        "GET",
                                        resource(tenant),
                                        jwt(
                                                new Actor(
                                                        otherAdmin.id(),
                                                        tenant.tenant(),
                                                        tenant.branch()),
                                                session(token),
                                                Map.of()),
                                        null)
                                .status())
                .isEqualTo(401);
        assertThat(
                        call(
                                        AUTH.getLast(),
                                        "GET",
                                        resource(other),
                                        jwt(
                                                new Actor(
                                                        admin.id(), other.tenant(), other.branch()),
                                                session(token),
                                                Map.of()),
                                        null)
                                .status())
                .isEqualTo(401);
        assertThat(
                        call(
                                        AUTH.getLast(),
                                        "GET",
                                        resource(tenant),
                                        jwt(
                                                bound,
                                                session(token),
                                                Map.of("access_profile", "ADMIN")),
                                        null)
                                .status())
                .isEqualTo(401);
        String deleted = support(admin, tenant);
        assertThat(call(AUTH.getLast(), "GET", resource(tenant), deleted, null).status())
                .isEqualTo(200);
        fixture.root.update(
                "delete from " + fixture.schema + ".tenant_support_access_logs where id=?",
                session(deleted));
        assertThat(call(AUTH.getLast(), "GET", resource(tenant), deleted, null).status())
                .isEqualTo(401);
        fixture.root.update(
                "update "
                        + fixture.schema
                        + ".tenant_support_access_logs set expires_at=clock_timestamp()-interval '1"
                        + " second' where id=?",
                session(token));
        assertThat(call(AUTH.getLast(), "GET", resource(tenant), token, null).status())
                .isEqualTo(401);
    }

    @Test
    void machineCredentialPurposeAndResultBindingAreEnforced() throws Exception {
        Actor admin = actor(true);
        String token = jwt(admin);
        var body =
                Map.of(
                        "credential",
                        token,
                        "method",
                        "GET",
                        "path",
                        "/api/v1/platform/tenants",
                        "profile",
                        "RECIPE");
        assertThat(
                        call(
                                        AUTH.getFirst(),
                                        "POST",
                                        "/internal/auth/v1/access-verify",
                                        ACCESS_CREDENTIALS.get("api-gateway"),
                                        body)
                                .status())
                .isEqualTo(403);
        assertThat(
                        call(
                                        AUTH.getFirst(),
                                        "POST",
                                        "/internal/auth/v1/access-verify",
                                        token,
                                        body)
                                .status())
                .isEqualTo(401);
        assertThat(
                        call(
                                        AUTH.getFirst(),
                                        "POST",
                                        "/api/v1/auth/logout",
                                        ACCESS_CREDENTIALS.get("api-gateway"),
                                        null)
                                .status())
                .isEqualTo(401);
        var valid =
                call(
                        AUTH.getFirst(),
                        "POST",
                        "/internal/auth/v1/access-verify",
                        ACCESS_CREDENTIALS.get("api-gateway"),
                        Map.of(
                                "credential",
                                token,
                                "method",
                                "GET",
                                "path",
                                "/api/v1/platform/tenants",
                                "profile",
                                "GATEWAY"));
        assertThat(valid.status()).isEqualTo(200);
        assertThat(valid.json().path("credentialDigest").asText())
                .isEqualTo(AccessVerificationService.digest(token));
        String registry = Files.readString(accessGrants);
        var validBody =
                Map.of(
                        "credential",
                        token,
                        "method",
                        "GET",
                        "path",
                        "/api/v1/platform/tenants",
                        "profile",
                        "GATEWAY");
        try {
            ObjectNode bundle = (ObjectNode) JSON.readTree(registry);
            ((ObjectNode) bundle.path("grants").get(0)).put("enabled", false);
            Files.writeString(accessGrants, JSON.writeValueAsString(bundle));
            assertThat(
                            call(
                                            AUTH.getLast(),
                                            "POST",
                                            "/internal/auth/v1/access-verify",
                                            ACCESS_CREDENTIALS.get("api-gateway"),
                                            validBody)
                                    .status())
                    .isEqualTo(401);
            bundle = (ObjectNode) JSON.readTree(registry);
            ((ObjectNode) bundle.path("grants").get(0))
                    .put("notBefore", Instant.now().minusSeconds(300).toString())
                    .put("expiresAt", Instant.now().minusSeconds(1).toString());
            Files.writeString(accessGrants, JSON.writeValueAsString(bundle));
            assertThat(
                            call(
                                            AUTH.getLast(),
                                            "POST",
                                            "/internal/auth/v1/access-verify",
                                            ACCESS_CREDENTIALS.get("api-gateway"),
                                            validBody)
                                    .status())
                    .isEqualTo(401);
            Files.writeString(accessGrants, "{}");
            assertThat(
                            call(
                                            AUTH.getLast(),
                                            "POST",
                                            "/internal/auth/v1/access-verify",
                                            ACCESS_CREDENTIALS.get("api-gateway"),
                                            validBody)
                                    .status())
                    .isEqualTo(503);
            Files.delete(accessGrants);
            assertThat(
                            call(
                                            AUTH.getLast(),
                                            "POST",
                                            "/internal/auth/v1/access-verify",
                                            ACCESS_CREDENTIALS.get("api-gateway"),
                                            validBody)
                                    .status())
                    .isEqualTo(503);
        } finally {
            Files.writeString(accessGrants, registry);
        }
        assertThat(
                        call(
                                        AUTH.getLast(),
                                        "POST",
                                        "/internal/auth/v1/access-verify",
                                        ACCESS_CREDENTIALS.get("api-gateway"),
                                        validBody)
                                .status())
                .isEqualTo(200);
    }

    @Test
    void authRestartKeepsDurableRevocations() throws Exception {
        Actor admin = actor(true), tenant = actor(false);
        String token = jwt(admin);
        call(AUTH.getLast(), "POST", "/api/v1/auth/logout", token, null);
        Process original = PROCESSES.getFirst();
        original.destroy();
        assertThat(original.waitFor(15, TimeUnit.SECONDS)).isTrue();
        startBinary(
                "auth-service",
                AUTH.getFirst(),
                Map.of(
                        "SPRING_DATASOURCE_URL",
                        fixture.url + "?currentSchema=" + fixture.schema,
                        "SPRING_DATASOURCE_USERNAME",
                        fixture.role,
                        "SPRING_DATASOURCE_PASSWORD",
                        fixture.password,
                        "JWT_PRIVATE_KEY_PATH",
                        Path.of(System.getenv("AUTH_TEST_SECRET_DIR"), "qa-private.pem")
                                .toUri()
                                .toString(),
                        "JWT_PUBLIC_KEY_PATH",
                        Path.of(System.getenv("AUTH_TEST_SECRET_DIR"), "qa-public.pem")
                                .toUri()
                                .toString(),
                        "AUTH_MFA_KEYSET_FILE",
                        mfaKeys.toString()));
        assertThat(call(AUTH.getFirst(), "GET", resource(tenant), token, null).status())
                .isEqualTo(401);
    }

    @Test
    void recipeDirectBearerAdmissionChecksRevocation() throws Exception {
        Actor admin = actor(true), tenant = actor(false);
        String token = support(admin, tenant);
        String path = "/api/v1/recipes/products/" + UUID.randomUUID() + "/deductions";
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        int coldDenials = 0, coldTimeouts = 0;
        while (true) {
            int status;
            try {
                status = call(recipe, "GET", path, token, null).status();
            } catch (HttpTimeoutException coldRoute) {
                coldTimeouts++;
                assertThat(System.nanoTime())
                        .as(
                                "Recipe protected readiness including transport timeouts bounded to"
                                        + " ten seconds")
                        .isLessThan(until);
                continue;
            }
            assertThat(System.nanoTime())
                    .as("Recipe protected readiness bounded to ten seconds")
                    .isLessThan(until);
            if (status == 404) {
                break;
            }
            assertThat(status).as("Recipe read-only readiness fails closed with503").isEqualTo(503);
            coldDenials++;
        }
        Files.writeString(
                output.resolve("readiness.log"),
                "recipe denied503=" + coldDenials + " transportTimeouts=" + coldTimeouts + "\n",
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
        assertThat(call(recipe, "GET", path, token, null).status()).isEqualTo(404);
        call(
                AUTH.getFirst(),
                "DELETE",
                "/api/v1/platform/tenants/support-sessions/" + session(token),
                jwt(admin),
                null);
        assertThat(call(recipe, "GET", path, token, null).status()).isEqualTo(401);
        encodedPathAdmissionControls();
    }

    /**
     * Real sockets preserve the request-target bytes; server access and mapping logs corroborate
     * routing.
     */
    Result rawGet(int port, String path, String token) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(4000);
            String request =
                    "GET "
                            + path
                            + " HTTP/1.1\r\nHost: 127.0.0.1:"
                            + port
                            + "\r\nAuthorization: Bearer "
                            + token
                            + "\r\nConnection: close\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            String response =
                    new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int status = Integer.parseInt(response.split(" ", 3)[1]);
            // Persist only the body as text: it can also be a firewall/container HTML rejection.
            return new Result(
                    status,
                    JSON.getNodeFactory()
                            .textNode(response.substring(response.indexOf("\r\n\r\n") + 4)));
        }
    }

    void encodedProbe(
            org.assertj.core.api.SoftAssertions checks,
            int port,
            String path,
            String token,
            String category,
            int expected,
            String expectedOperation)
            throws Exception {
        Result result = rawGet(port, path, token);
        Files.writeString(
                output.resolve("encoded-path.jsonl"),
                JSON.writeValueAsString(
                                Map.of(
                                        "rawRequestTarget",
                                        path,
                                        "method",
                                        "GET",
                                        "port",
                                        port,
                                        "tokenCategory",
                                        category,
                                        "expectedStatus",
                                        expected,
                                        "actualStatus",
                                        result.status(),
                                        "responseBody",
                                        result.json().asText(),
                                        "expectedOperation",
                                        expectedOperation,
                                        "corroboration",
                                        "server access log and RequestMappingHandlerMapping log"))
                        + "\n",
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
        checks.assertThat(result.status()).as(category + " GET " + path).isEqualTo(expected);
        if (expected == 401 || expected == 403 || expected == 503) {
            checks.assertThat(result.json().asText())
                    .as("denied response has no tenant collection or Recipe business result")
                    .doesNotContain("\"tenantCode\"", "RECIPE_NOT_FOUND");
        }
    }

    void encodedPathAdmissionControls() throws Exception {
        var checks = new org.assertj.core.api.SoftAssertions();
        Actor admin = actor(true), tenant = actor(false);
        String valid = jwt(admin), revoked = jwt(admin), support = support(admin, tenant);
        String ordinary = jwt(tenant), revokedOrdinary = jwt(tenant);
        assertThat(call(AUTH.getFirst(), "POST", "/api/v1/auth/logout", revoked, null).status())
                .isEqualTo(200);
        assertThat(
                        call(AUTH.getFirst(), "POST", "/api/v1/auth/logout", revokedOrdinary, null)
                                .status())
                .isEqualTo(200);
        for (String path :
                List.of(
                        "/api/v1/platform/tenants",
                        "/a%70i/v1/platform/tenants",
                        "/api/v1/platfor%6d/tenants")) {
            encodedProbe(
                    checks,
                    AUTH.getFirst(),
                    path,
                    valid,
                    "valid ordinary platform admin",
                    200,
                    "tenant list reached");
            encodedProbe(
                    checks,
                    AUTH.getFirst(),
                    path,
                    revoked,
                    "revoked ordinary platform admin",
                    401,
                    "no controller");
            encodedProbe(
                    checks,
                    AUTH.getFirst(),
                    path,
                    support,
                    "valid bound support session",
                    403,
                    "no controller");
        }
        String product = UUID.randomUUID().toString();
        for (String path :
                List.of(
                        "/api/v1/recipes/products/" + product + "/deductions",
                        "/api/v1/recip%65s/products/" + product + "/deductions",
                        "/a%70i/v1/recipes/products/" + product + "/deductions")) {
            encodedProbe(
                    checks,
                    recipe,
                    path,
                    ordinary,
                    "valid ordinary OWNER with signed tenant/branch",
                    404,
                    "Recipe product lookup reached");
            encodedProbe(
                    checks,
                    recipe,
                    path,
                    revokedOrdinary,
                    "revoked ordinary OWNER",
                    401,
                    "no controller");
            encodedProbe(
                    checks,
                    recipe,
                    path,
                    valid,
                    "ordinary admin missing signed tenant scope",
                    403,
                    "no controller");
        }
        for (String path :
                List.of(
                        "/api%2fv1/platform/tenants",
                        "/a%2570i/v1/platform/tenants", "/api/v1/platform/tenants;alias=x")) {
            encodedProbe(
                    checks,
                    AUTH.getFirst(),
                    path,
                    valid,
                    "ambiguous alias firewall control",
                    400,
                    "no controller");
        }
        String registry = Files.readString(accessGrants);
        try {
            Files.writeString(accessGrants, "{}");
            for (String path :
                    List.of(
                            "/api/v1/recipes/products/" + product + "/deductions",
                            "/api/v1/recip%65s/products/" + product + "/deductions")) {
                encodedProbe(
                        checks,
                        recipe,
                        path,
                        ordinary,
                        "valid OWNER authority trust unavailable",
                        503,
                        "no controller");
            }
        } finally {
            Files.writeString(accessGrants, registry);
        }
        String pg = ownedContainer("PG");
        docker(List.of("pause", pg));
        try {
            for (String path :
                    List.of(
                            "/api/v1/platform/tenants",
                            "/a%70i/v1/platform/tenants",
                            "/api/v1/platfor%6d/tenants")) {
                encodedProbe(
                        checks,
                        AUTH.getFirst(),
                        path,
                        valid,
                        "valid ordinary admin PostgreSQL authority unavailable",
                        503,
                        "no controller");
            }
        } finally {
            docker(List.of("unpause", pg));
        }
        checks.assertAll();
    }

    Result tableCall(String method, String path, Actor actor, Map<String, ?> body)
            throws Exception {
        var request =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + table + path))
                        .timeout(Duration.ofSeconds(15))
                        .header("X-Internal-Secret", internal)
                        .header("X-Tenant-Id", actor.tenant().toString())
                        .header("X-Branch-Id", actor.branch().toString())
                        .header("X-User-Id", actor.id().toString())
                        .header("X-User-Role", "OWNER")
                        .header("Content-Type", "application/json");
        request.method(
                method,
                body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Result(response.statusCode(), JSON.readTree(response.body()));
    }

    @Test
    void tableConnectAndSubscribeCheckRevocation() throws Exception {
        Actor actor = actor(false);
        String token = jwt(actor);
        // Read-only fixture readiness and CRUD setup have a separate 15s transport cap.
        // Actual JWT verification and WS admission retain 750/1000ms security bounds.
        assertThat(
                        tableCall("GET", "/api/v1/areas?branchId=" + actor.branch(), actor, null)
                                .status())
                .isEqualTo(200);
        var area =
                tableCall(
                        "POST",
                        "/api/v1/areas?branchId=" + actor.branch(),
                        actor,
                        Map.of("areaCode", "QA", "areaName", "QA"));
        assertThat(area.status()).isEqualTo(201);
        var created =
                tableCall(
                        "POST",
                        "/api/v1/tables?branchId=" + actor.branch(),
                        actor,
                        Map.of(
                                "areaId",
                                area.json().path("data").path("id").asText(),
                                "tableCode",
                                "T1",
                                "tableName",
                                "QA",
                                "capacity",
                                4));
        assertThat(created.status()).isEqualTo(201);
        String id = created.json().path("data").path("id").asText();
        String lock = "/api/v1/tables/" + id + "/lock?branchId=" + actor.branch();
        // Warm the real decoder/JWKS and machine transport before measuring admission.
        // Each rejected cold connection remains denied; no production retry or bound changes.
        boolean ready = false;
        for (int attempt = 0; attempt < 5 && !ready; attempt++) {
            try (var probe = new Ws(table)) {
                probe.send("CONNECT\naccept-version:1.2\nAuthorization:Bearer " + token + "\n\n\0");
                String frame = probe.frames.poll(3, TimeUnit.SECONDS);
                ready = frame != null && frame.startsWith("CONNECTED");
            }
        }
        assertThat(ready).as("actual WebSocket protected readiness").isTrue();
        try (var ws = new Ws(table);
                var other = new Ws(table, true)) {
            String connect =
                    "CONNECT\naccept-version:1.2\nAuthorization:Bearer " + token + "\n\n\0";
            ws.send(connect);
            other.send(connect);
            assertThat(ws.frames.poll(3, TimeUnit.SECONDS)).startsWith("CONNECTED");
            assertThat(other.frames.poll(3, TimeUnit.SECONDS)).startsWith("CONNECTED");
            String subscription =
                    "SUBSCRIBE\nid:one\nreceipt:subscribed\ndestination:/topic/tenants/"
                            + actor.tenant()
                            + "/branches/"
                            + actor.branch()
                            + "/tables\n\n\0";
            // SimpleBroker has no SUBSCRIBE RECEIPT support. Verify delivery itself
            // for both retained transports; keep every original native assertion.
            ws.send(subscription);
            other.send(subscription);
            var latencies = new ArrayList<Long>();
            long measured = System.nanoTime();
            for (int i = 0; i < 16; i++) {
                long started = System.nanoTime();
                assertThat(
                                tableCall(
                                                "POST",
                                                lock,
                                                actor,
                                                Map.of("lockedBy", actor.id().toString()))
                                        .status())
                        .isEqualTo(200);
                String frame = ws.frames.poll(3, TimeUnit.SECONDS);
                if (frame != null && frame.startsWith("RECEIPT")) {
                    frame = ws.frames.poll(3, TimeUnit.SECONDS);
                }
                assertThat(frame).startsWith("MESSAGE").contains(id);
                assertThat(other.frames.poll(3, TimeUnit.SECONDS))
                        .startsWith("MESSAGE")
                        .contains(id);
                latencies.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
                started = System.nanoTime();
                assertThat(tableCall("DELETE", lock, actor, null).status()).isEqualTo(200);
                assertThat(ws.frames.poll(3, TimeUnit.SECONDS)).startsWith("MESSAGE").contains(id);
                assertThat(other.frames.poll(3, TimeUnit.SECONDS))
                        .startsWith("MESSAGE")
                        .contains(id);
                latencies.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            }
            double seconds = (System.nanoTime() - measured) / 1e9;
            latencies.sort(Long::compareTo);
            Files.writeString(
                    output.resolve("performance-ws.json"),
                    JSON.writeValueAsString(
                            Map.of(
                                    "messages",
                                    64,
                                    "subscribers",
                                    2,
                                    "verificationRequests",
                                    64,
                                    "mutations",
                                    32,
                                    "latencyPopulation",
                                    "32 paired native-and-SockJS deliveries",
                                    "p50Millis",
                                    latencies.get(15),
                                    "p95Millis",
                                    latencies.get(30),
                                    "p99Millis",
                                    latencies.get(31),
                                    "throughput",
                                    64 / seconds,
                                    "scope",
                                    "isolated HTTP mutation until both native and SockJS WebSocket"
                                        + " delivery through actual Auth/PostgreSQL; not production"
                                        + " capacity")));
            revokeUser(actor);
            other.send(subscription.replace("id:one", "id:after-revoke"));
            assertThat(
                            tableCall(
                                            "POST",
                                            lock,
                                            actor,
                                            Map.of("lockedBy", actor.id().toString()))
                                    .status())
                    .isEqualTo(200);
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while ((!ws.closed.get() || !other.closed.get()) && System.nanoTime() < until) {
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
            }
            assertThat(ws.closed.get()).isTrue();
            assertThat(other.closed.get()).isTrue();
            assertThat(ws.frames.stream().noneMatch(f -> f.startsWith("MESSAGE"))).isTrue();
            assertThat(other.frames.stream().noneMatch(f -> f.startsWith("MESSAGE"))).isTrue();
        }
        for (boolean sockJs : new boolean[] {false, true}) {
            try (var rejected = new Ws(table, sockJs)) {
                rejected.send(
                        "CONNECT\naccept-version:1.2\nAuthorization:Bearer " + token + "\n\n\0");
                String frame = rejected.frames.poll(3, TimeUnit.SECONDS);
                assertThat(frame == null || !frame.startsWith("CONNECTED")).isTrue();
            }
        }
    }

    @Test
    void representativeHttpWorkloadRecordsLatencyAndDenials() throws Exception {
        Actor admin = actor(true), tenant = actor(false);
        String token = jwt(admin);
        var latencies = new ArrayList<Long>();
        int denied = 0;
        long started = System.nanoTime();
        try (var executor = Executors.newFixedThreadPool(8)) {
            var work = new ArrayList<Future<long[]>>();
            for (int i = 0; i < 64; i++) {
                work.add(
                        executor.submit(
                                () -> {
                                    long start = System.nanoTime();
                                    int status =
                                            call(
                                                            AUTH.getLast(),
                                                            "GET",
                                                            resource(tenant),
                                                            token,
                                                            null)
                                                    .status();
                                    return new long[] {
                                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start),
                                        status
                                    };
                                }));
            }
            for (var result : work) {
                var measurement = result.get(15, TimeUnit.SECONDS);
                assertThat(measurement[1]).isIn(200L, 503L);
                if (measurement[1] == 503) {
                    denied++;
                }
                latencies.add(measurement[0]);
            }
        }
        latencies.sort(Long::compareTo);
        double seconds = (System.nanoTime() - started) / 1e9;
        var metrics =
                new HashMap<String, Object>(
                        Map.of(
                                "requests",
                                64,
                                "concurrency",
                                8,
                                "path",
                                "actual Direct Auth tenant detail",
                                "p50Millis",
                                latencies.get(31),
                                "p95Millis",
                                latencies.get(60),
                                "p99Millis",
                                latencies.get(63),
                                "throughput",
                                64 / seconds,
                                "denied503",
                                denied,
                                "databaseConnectionMetrics",
                                "not measured",
                                "scope",
                                "isolated end-to-end HTTP; not production SLA"));
        long maximum = 0;
        try (var blocker = fixture.root.getDataSource().getConnection();
                var executor = Executors.newFixedThreadPool(32)) {
            blocker.setAutoCommit(false);
            try (var statement = blocker.createStatement()) {
                statement.execute(
                        "lock table "
                                + fixture.schema
                                + ".auth_access_user_state in access exclusive mode");
            }
            var pending = new ArrayList<Future<long[]>>();
            for (int i = 0; i < 32; i++) {
                pending.add(
                        executor.submit(
                                () -> {
                                    long begin = System.nanoTime();
                                    int status =
                                            call(
                                                            AUTH.getLast(),
                                                            "GET",
                                                            resource(tenant),
                                                            token,
                                                            null)
                                                    .status();
                                    return new long[] {
                                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin),
                                        status
                                    };
                                }));
            }
            for (var future : pending) {
                var result = future.get(5, TimeUnit.SECONDS);
                assertThat(result[1]).isEqualTo(503);
                maximum = Math.max(maximum, result[0]);
            }
            blocker.rollback();
        }
        metrics.put("blockedAuthorityRequests", 32);
        metrics.put("blockedAuthorityMaxHttpMillis", maximum);
        Files.writeString(output.resolve("performance.json"), JSON.writeValueAsString(metrics));
    }

    static final class Ws implements WebSocket.Listener, AutoCloseable {
        final ArrayBlockingQueue<String> frames = new ArrayBlockingQueue<>(16);
        final AtomicBoolean closed = new AtomicBoolean();
        final StringBuilder buffer = new StringBuilder();
        final CompletableFuture<Void> opened = new CompletableFuture<>();
        final boolean sockJs;
        final WebSocket socket;

        Ws(int port) {
            this(port, false);
        }

        Ws(int port, boolean sockJs) {
            this.sockJs = sockJs;
            String path =
                    sockJs ? "/ws/tables/000/" + UUID.randomUUID() + "/websocket" : "/ws/tables";
            socket =
                    HTTP.newWebSocketBuilder()
                            .connectTimeout(Duration.ofSeconds(5))
                            .buildAsync(URI.create("ws://127.0.0.1:" + port + path), this)
                            .join();
            if (sockJs) {
                opened.orTimeout(3, TimeUnit.SECONDS).join();
            }
        }

        void send(String frame) {
            try {
                socket.sendText(sockJs ? JSON.writeValueAsString(List.of(frame)) : frame, true)
                        .join();
            } catch (Exception failure) {
                throw new IllegalStateException("Cannot send owned fixture frame", failure);
            }
        }

        @Override
        public void onOpen(WebSocket socket) {
            socket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                String wire = buffer.toString();
                buffer.setLength(0);
                try {
                    if (!sockJs) {
                        frames.offer(wire);
                    } else if (wire.equals("o")) {
                        opened.complete(null);
                    } else if (wire.startsWith("a")) {
                        for (var frame : JSON.readTree(wire.substring(1))) {
                            frames.offer(frame.asText());
                        }
                    } else if (wire.startsWith("c")) {
                        closed.set(true);
                    }
                } catch (Exception failure) {
                    closed.set(true);
                    opened.completeExceptionally(
                            new IllegalStateException("Invalid owned SockJS fixture frame"));
                    socket.abort();
                }
            }
            socket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket socket, int status, String reason) {
            closed.set(true);
            return null;
        }

        @Override
        public void onError(WebSocket socket, Throwable failure) {
            closed.set(true);
            opened.completeExceptionally(failure);
        }

        @Override
        public void close() {
            socket.abort();
        }
    }
}
