package com.bf.auth.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.bf.auth.service.AccessVerificationService;
import com.bf.auth.service.IdentityProofs;
import com.bf.auth.service.impl.PasswordResetTokenServiceImpl;
import com.bf.auth.service.impl.TotpServiceImpl;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.SignedJWT;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

@EnabledIfEnvironmentVariable(
        named = "AUTH_TEST_JDBC_URL",
        matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/auth_identity_test")
class IdentityLifecycleProvidersPostgresTest {
    static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    static final HttpClient HTTP =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    static final List<Process> PROCESSES = new ArrayList<>();
    static final List<Integer> AUTH = new ArrayList<>(), GATEWAY = new ArrayList<>();
    static IdentityFixture fixture;
    static Path output;
    static String internal;
    static String orderBranchCredential;
    static Path accessGrants;
    static final Map<String, String> ACCESS_CREDENTIALS = new HashMap<>();

    static void accessGrants() throws Exception {
        var grants = new ArrayList<Map<String, Object>>();
        Instant now = Instant.now();
        for (String service : List.of("api-gateway", "recipe-service", "table-service")) {
            String credential = ACCESS_CREDENTIALS.computeIfAbsent(service, k -> token());
            CANARIES.add(credential);
            grants.add(
                    Map.of(
                            "credentialId",
                            service,
                            "serviceId",
                            service,
                            "audience",
                            "auth-service",
                            "environment",
                            "isolated-qa",
                            "verifier",
                            AccessVerificationService.digest(credential),
                            "notBefore",
                            now.minusSeconds(30).toString(),
                            "expiresAt",
                            now.plusSeconds(3600).toString(),
                            "enabled",
                            true,
                            "actions",
                            List.of("ACCESS_VERIFY"),
                            "grantRevision",
                            "qa-1"));
        }
        Path next = accessGrants.resolveSibling("access-grants.next");
        Files.writeString(
                next,
                JSON.writeValueAsString(
                        Map.of(
                                "schemaVersion",
                                1,
                                "validUntil",
                                now.plusSeconds(240).toString(),
                                "grants",
                                grants)));
        Files.move(
                next,
                accessGrants,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE);
    }

    static final List<String> CANARIES = new CopyOnWriteArrayList<>();
    static final AtomicLong NEXT_CASE = new AtomicLong(System.nanoTime());

    record Response(int status, JsonNode body, HttpResponse<String> raw) {}

    static String token() {
        return new IdentityProofs().issue();
    }

    static int port() throws Exception {
        try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    @BeforeEach
    void respectNormalGatewayBudgetBetweenCases() throws Exception {
        accessGrants();
        // Real loopback clients share the production IP bucket. Pace case boundaries
        // using its advertised refill interval; requests within concurrency cases stay concurrent.
        long remaining;
        while ((remaining = NEXT_CASE.get() - System.nanoTime()) > 0) {
            LockSupport.parkNanos(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)));
        }
    }

    @BeforeAll
    static void start() throws Exception {
        fixture = new IdentityFixture();
        output =
                Files.createDirectories(
                        IdentityFixture.REPO.resolve(
                                (System.getenv("AUTH_REVOCATION_RUN") == null
                                                ? "build/qip-d02/providers/"
                                                : "build/qip-d03/providers/")
                                        + System.getenv("BF_QA_RUN_ID")));
        internal = token();
        orderBranchCredential = token();
        CANARIES.add(orderBranchCredential);
        accessGrants = Path.of(System.getenv("AUTH_TEST_SECRET_DIR")).resolve("access-grants.json");
        accessGrants();
        mfaKeys = Path.of(System.getenv("AUTH_TEST_SECRET_DIR")).resolve("qa-mfa.json");
        for (String kid : List.of("first", "next")) {
            byte[] key = new byte[32];
            new SecureRandom().nextBytes(key);
            KEYSET.put(kid, Base64.getEncoder().encodeToString(key));
            CANARIES.add(KEYSET.get(kid));
        }
        writeKeys("first", true);
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        Path privateKey = Path.of(System.getenv("AUTH_TEST_SECRET_DIR")).resolve("qa-private.pem"),
                publicKey = Path.of(System.getenv("AUTH_TEST_SECRET_DIR")).resolve("qa-public.pem");
        Files.writeString(
                privateKey,
                "-----BEGIN PRIVATE KEY-----\n"
                        + Base64.getMimeEncoder(64, new byte[] {10})
                                .encodeToString(pair.getPrivate().getEncoded())
                        + "\n-----END PRIVATE KEY-----");
        Files.writeString(
                publicKey,
                "-----BEGIN PUBLIC KEY-----\n"
                        + Base64.getMimeEncoder(64, new byte[] {10})
                                .encodeToString(pair.getPublic().getEncoded())
                        + "\n-----END PUBLIC KEY-----");
        try {
            for (int i = 0; i < 2; i++) {
                int auth = port();
                AUTH.add(auth);
                startBinary(
                        "auth-service",
                        auth,
                        Map.of(
                                "SPRING_DATASOURCE_URL",
                                fixture.url + "?currentSchema=" + fixture.schema,
                                "SPRING_DATASOURCE_USERNAME",
                                fixture.role,
                                "SPRING_DATASOURCE_PASSWORD",
                                fixture.password,
                                "JWT_PRIVATE_KEY_PATH",
                                privateKey.toUri().toString(),
                                "JWT_PUBLIC_KEY_PATH",
                                publicKey.toUri().toString(),
                                "AUTH_MFA_KEYSET_FILE",
                                mfaKeys.toString(),
                                "AUTH_BRANCH_PLAN_CAPS_ENABLED",
                                "true",
                                "AUTH_OWNER_MFA_ENROLLMENT_ENABLED",
                                "true"));
                int gateway = port();
                GATEWAY.add(gateway);
                startBinary(
                        "api-gateway",
                        gateway,
                        Map.of(
                                "AUTH_SERVICE_URL",
                                "http://127.0.0.1:" + auth,
                                "GATEWAY_AUTH_JWK_SET_URI",
                                "http://127.0.0.1:" + auth + "/.well-known/jwks.json"));
            }
            warmProtectedIdentityReadiness();
        } catch (Throwable failure) {
            stop();
            throw failure;
        }
    }

    static void warmProtectedIdentityReadiness() throws Exception {
        // Separate setup actor: issue once through actual Auth. Never retry MFA operations
        // or the management request asserted by any of the unchanged22 test methods.
        Admin actor = admin(true);
        var login =
                post(
                        AUTH.getFirst(),
                        "/api/v1/platform/auth/login",
                        Map.of("usernameOrEmail", actor.username(), "password", actor.password()),
                        null);
        assertThat(login.status()).as("owned readiness actor login").isEqualTo(200);
        String proof = login.body().path("data").path("tempToken").asText();
        CANARIES.add(proof);
        var verified =
                post(
                        AUTH.getLast(),
                        "/api/v1/platform/auth/verify-2fa",
                        Map.of("tempToken", proof, "code", code(actor.secret())),
                        null);
        assertThat(verified.status()).as("owned readiness actor MFA issued once").isEqualTo(200);
        String bearer = verified.body().path("data").path("accessToken").asText();
        CANARIES.add(bearer);
        for (int gateway : GATEWAY) {
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (true) {
                int status;
                try {
                    status =
                            HTTP.send(
                                            HttpRequest.newBuilder(
                                                            URI.create(
                                                                    "http://127.0.0.1:"
                                                                            + gateway
                                                                            + "/api/v1/platform/tenants"))
                                                    .timeout(Duration.ofSeconds(2))
                                                    .header("Authorization", "Bearer " + bearer)
                                                    .GET()
                                                    .build(),
                                            HttpResponse.BodyHandlers.discarding())
                                    .statusCode();
                } catch (IOException unavailable) {
                    status = 0;
                }
                Files.writeString(
                        output.resolve("access-readiness.log"),
                        "gateway=" + gateway + " status=" + status + "\n",
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND);
                assertThat(System.nanoTime())
                        .as("protected startup readiness bounded to ten seconds")
                        .isLessThan(until);
                if (status == 200) {
                    break;
                }
                assertThat(status)
                        .as("cold dependency remains fail closed; no401/403 retry")
                        .isIn(0, 503);
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(100));
            }
        }
    }

    static void startBinary(String module, int port, Map<String, String> extra) throws Exception {
        Path jar;
        try (var jars = Files.list(IdentityFixture.REPO.resolve(module + "/build/libs"))) {
            jar =
                    jars.filter(
                                    p ->
                                            p.toString().endsWith(".jar")
                                                    && !p.toString().contains("-plain")
                                                    && !p.toString().contains("-stubs"))
                            .findFirst()
                            .orElseThrow();
        }
        var builder =
                new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-Xmx256m",
                        "-jar",
                        jar.toString());
        var env = builder.environment();
        var prior = new HashMap<>(env);
        env.clear();
        for (String name :
                List.of(
                        "PATH",
                        "Path",
                        "SystemRoot",
                        "SYSTEMROOT",
                        "WINDIR",
                        "TEMP",
                        "TMP",
                        "USERPROFILE")) {
            if (prior.containsKey(name)) {
                env.put(name, prior.get(name));
            }
        }
        env.put("BF_QA_RUN_ID", System.getenv("BF_QA_RUN_ID"));
        if (System.getenv("AUTH_REVOCATION_RUN") != null && !module.equals("api-gateway")) {
            env.put("SERVER_TOMCAT_ACCESSLOG_ENABLED", "true");
            env.put("SERVER_TOMCAT_ACCESSLOG_DIRECTORY", output.toString());
            env.put("SERVER_TOMCAT_ACCESSLOG_PREFIX", module + "-" + port + "-access");
            env.put("SERVER_TOMCAT_ACCESSLOG_PATTERN", "%r %s");
            env.put("SERVER_TOMCAT_ACCESSLOG_BUFFERED", "false");
            env.put(
                    "LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_WEB_SERVLET_MVC_METHOD_ANNOTATION_REQUESTMAPPINGHANDLERMAPPING",
                    "TRACE");
        }
        env.put("BF_SERVICE_TRUST_ALLOW_LOOPBACK_HTTP", "true");
        env.put("BF_SERVICE_TRUST_ENVIRONMENT", "isolated-qa");
        env.put("ACCESS_VERIFY_GRANTS_FILE", accessGrants.toString());
        if (ACCESS_CREDENTIALS.containsKey(module)) {
            env.put("ACCESS_VERIFY_CREDENTIAL", ACCESS_CREDENTIALS.get(module));
        }
        if (module.equals("api-gateway")) {
            env.put(
                    "ACCESS_VERIFY_URI",
                    extra.get("AUTH_SERVICE_URL") + "/internal/auth/v1/access-verify");
        }
        env.putAll(
                Map.of(
                        "SERVER_ADDRESS",
                        "127.0.0.1",
                        "SERVER_PORT",
                        "" + port,
                        "SPRING_PROFILES_ACTIVE",
                        "test",
                        "SPRING_CONFIG_LOCATION",
                        "classpath:/application.yml",
                        "SPRING_FLYWAY_ENABLED",
                        "false",
                        "SPRING_JPA_HIBERNATE_DDL_AUTO",
                        "none",
                        "SPRING_JPA_SHOW_SQL",
                        "false",
                        "SPRING_JPA_OPEN_IN_VIEW",
                        "false",
                        "SPRING_DATA_REDIS_HOST",
                        "127.0.0.1",
                        "SPRING_DATA_REDIS_PORT",
                        System.getenv("AUTH_TEST_REDIS_PORT")));
        env.put("SECURITY_INTERNAL_SECRET_KEY", internal);
        env.put("INTERNAL_GATEWAY_SECRET", internal);
        env.put("ORDER_DEP_BRANCH_SECRET", orderBranchCredential);
        env.put("GATEWAY_AUTH_ENABLED", "true");
        env.put("SPRING_DATASOURCE_HIKARI_CONNECTION_TIMEOUT", "250");
        env.put("SPRING_DATASOURCE_HIKARI_VALIDATION_TIMEOUT", "250");
        env.putAll(extra);
        builder.directory(output.toFile())
                .redirectErrorStream(true)
                .redirectOutput(output.resolve(module + "-" + port + ".log").toFile());
        Process process = builder.start();
        PROCESSES.add(process);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(100);
        while (true) {
            if (!process.isAlive()) {
                throw new AssertionError("Owned provider startup failed: " + module);
            }
            try {
                if (HTTP.send(
                                        HttpRequest.newBuilder(
                                                        URI.create(
                                                                "http://127.0.0.1:"
                                                                        + port
                                                                        + "/v3/api-docs"))
                                                .timeout(Duration.ofSeconds(2))
                                                .GET()
                                                .build(),
                                        HttpResponse.BodyHandlers.discarding())
                                .statusCode()
                        == 200) {
                    return;
                }
            } catch (IOException ignored) {
            }
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Owned provider startup timeout: " + module);
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(50));
        }
    }

    @AfterAll
    static void stop() throws Exception {
        for (Process p : PROCESSES) {
            if (p.isAlive()) {
                p.destroy();
                if (!p.waitFor(10, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                    assertThat(p.waitFor(10, TimeUnit.SECONDS))
                            .as("owned provider terminated")
                            .isTrue();
                }
            }
        }
        if (output != null) {
            Files.deleteIfExists(
                    Path.of(System.getenv("AUTH_TEST_SECRET_DIR")).resolve("qa-private.pem"));
            Files.deleteIfExists(
                    Path.of(System.getenv("AUTH_TEST_SECRET_DIR")).resolve("qa-public.pem"));
        }
        if (fixture != null) {
            fixture.close();
            fixture = null;
        }
        if (accessGrants != null) {
            Files.deleteIfExists(accessGrants);
        }
        if (mfaKeys != null) {
            Files.deleteIfExists(mfaKeys);
            Files.deleteIfExists(mfaKeys.resolveSibling("qa-mfa.next"));
        }
        if (output != null) {
            try (var logs = Files.list(output)) {
                for (Path log : logs.filter(p -> p.toString().endsWith(".log")).toList()) {
                    String text = Files.readString(log);
                    for (String canary : CANARIES) {
                        assertThat(text.contains(canary))
                                .as("credential absent from provider log")
                                .isFalse();
                    }
                    Files.writeString(
                            log,
                            text.replaceAll(
                                    "(?m)^.*Using generated security password:.*$",
                                    "[unused generated development password redacted]"));
                }
            }
        }
        if (output != null) {
            Files.writeString(
                    output.resolve("process-cleanup.json"),
                    JSON.writeValueAsString(
                            Map.of(
                                    "runId",
                                    System.getenv("BF_QA_RUN_ID"),
                                    "allStopped",
                                    PROCESSES.stream().noneMatch(Process::isAlive),
                                    "processIds",
                                    PROCESSES.stream().map(Process::pid).toList())));
        }
    }

    static Response post(int gateway, String path, Object body, String proof) throws Exception {
        var request =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + gateway + path))
                        .timeout(Duration.ofSeconds(65))
                        .header("Content-Type", "application/json");
        if (proof != null) {
            request.header("X-Registration-Proof", proof);
            CANARIES.add(proof);
        }
        if (body instanceof Map<?, ?> m && m.get("password") instanceof String password) {
            CANARIES.add(password);
        }
        var response =
                HTTP.send(
                        request.POST(
                                        HttpRequest.BodyPublishers.ofString(
                                                JSON.writeValueAsString(body)))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        var capacity = response.headers().firstValue("X-RateLimit-Burst-Capacity");
        var rate = response.headers().firstValue("X-RateLimit-Replenish-Rate");
        if (capacity.isPresent() && rate.isPresent()) {
            long burst = Long.parseLong(capacity.get()), refill = Long.parseLong(rate.get());
            assertThat(refill).isPositive();
            // One extra second accounts for the real limiter's integer-second clock.
            long ready =
                    System.nanoTime() + TimeUnit.SECONDS.toNanos((burst + refill - 1) / refill + 1);
            NEXT_CASE.accumulateAndGet(ready, Math::max);
        }
        var parsed = JSON.readTree(response.body());
        for (String field :
                List.of("registrationProof", "tempToken", "accessToken", "secret", "qrCodeUri")) {
            if (parsed.path("data").path(field).isTextual()) {
                CANARIES.add(parsed.path("data").path(field).asText());
            }
        }
        return new Response(response.statusCode(), parsed, response);
    }

    static JsonNode account() throws Exception {
        String id = UUID.randomUUID().toString().replace("-", "");
        var result =
                post(
                        GATEWAY.getFirst(),
                        "/api/v1/auth/registration/account",
                        Map.of(
                                "fullName",
                                "Fixture Owner",
                                "phone",
                                "0"
                                        + String.format(
                                                "%010d",
                                                Math.abs(
                                                        UUID.randomUUID().getLeastSignificantBits()
                                                                % 10000000000L)),
                                "email",
                                id + "@example.invalid"),
                        null);
        assertThat(result.status()).isEqualTo(201);
        assertThat(result.raw().headers().firstValue("Cache-Control")).contains("no-store");
        return result.body().path("data");
    }

    static Map<String, Object> store(JsonNode account, String code) {
        return Map.of(
                "userId",
                account.path("userId").asText(),
                "storeName",
                "Fixture Store",
                "tenantCode",
                code,
                "password",
                "QA" + token().substring(0, 20));
    }

    static int count(String table) {
        return fixture.root.queryForObject(
                "select count(*) from " + fixture.schema + "." + table, Integer.class);
    }

    record StaffActor(
            UUID tenant, UUID branch, UUID user, String username, String pin, String role) {}

    static UUID staffTenant() {
        UUID id = UUID.randomUUID();
        fixture.root.update(
                "insert into "
                        + fixture.schema
                        + ".tenants(id,tenant_code,tenant_name,status) values (?,?,?,'ACTIVE')",
                id,
                "qa-" + id,
                "Owned staff verification");
        return id;
    }

    static UUID staffBranch(UUID tenant, boolean primary) {
        UUID id = UUID.randomUUID();
        fixture.root.update(
                "insert into "
                        + fixture.schema
                        + ".branches(id,tenant_id,branch_code,name,is_default) values (?,?,?,?,?)",
                id,
                tenant,
                id.toString().substring(0, 12),
                "Owned branch",
                primary);
        return id;
    }

    static StaffActor staffActor(
            UUID tenant, UUID branch, String username, String pin, String role) {
        UUID id = UUID.randomUUID();
        fixture.root.update(
                "insert into "
                        + fixture.schema
                        + ".users(id,tenant_id,branch_id,username,password_hash,full_name,role_code,status)"
                        + " values (?,?,?,?,?,?,?,'ACTIVE')",
                id,
                tenant,
                branch,
                username,
                new BCryptPasswordEncoder().encode(pin),
                "Owned staff",
                role);
        fixture.root.update(
                "insert into "
                        + fixture.schema
                        + ".user_roles(user_id,role_id,tenant_id) select ?,id,? from "
                        + fixture.schema
                        + ".roles where role_code=?",
                id,
                tenant,
                role);
        return new StaffActor(tenant, branch, id, username, pin, role);
    }

    static StaffActor staffActor() {
        UUID tenant = staffTenant();
        return staffActor(
                tenant,
                staffBranch(tenant, true),
                "staff_" + token().substring(0, 12).replace('-', '_'),
                "123456",
                "MANAGER");
    }

    static Map<String, String> staffContext(UUID tenant, UUID branch) {
        var headers = new HashMap<String, String>();
        if (tenant != null) {
            headers.put("X-Tenant-Id", tenant.toString());
        }
        if (branch != null) {
            headers.put("X-Branch-Id", branch.toString());
        }
        return headers;
    }

    static Response staffLogin(
            int gateway, String username, String pin, Map<String, String> headers)
            throws Exception {
        var request =
                HttpRequest.newBuilder(
                                URI.create(
                                        "http://127.0.0.1:"
                                                + gateway
                                                + "/api/v1/auth/staffs/login"))
                        .timeout(Duration.ofSeconds(65))
                        .header("Content-Type", "application/json");
        headers.forEach(request::header);
        // No bearer, internal credential, token factory or authentication double.
        var response =
                HTTP.send(
                        request.POST(
                                        HttpRequest.BodyPublishers.ofString(
                                                JSON.writeValueAsString(
                                                        Map.of("username", username, "pin", pin))))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        response.headers()
                .firstValue("X-RateLimit-Replenish-Rate")
                .ifPresent(
                        rate -> {
                            long refill = Long.parseLong(rate);
                            long burst =
                                    Long.parseLong(
                                            response.headers()
                                                    .firstValue("X-RateLimit-Burst-Capacity")
                                                    .orElseThrow());
                            NEXT_CASE.accumulateAndGet(
                                    System.nanoTime()
                                            + TimeUnit.SECONDS.toNanos(
                                                    (burst + refill - 1) / refill + 1),
                                    Math::max);
                        });
        JsonNode body = JSON.readTree(response.body());
        if (body.path("data").path("accessToken").isTextual()) {
            CANARIES.add(body.path("data").path("accessToken").asText());
        }
        Files.writeString(
                output.resolve("staff-login-observations.jsonl"),
                JSON.writeValueAsString(
                                Map.of(
                                        "status",
                                        response.statusCode(),
                                        "applicationCode",
                                        body.path("code").asInt(),
                                        "tokenIssued",
                                        body.path("data").path("accessToken").isTextual(),
                                        "tenantSelectorPresent",
                                        headers.containsKey("X-Tenant-Id"),
                                        "branchSelectorPresent",
                                        headers.containsKey("X-Branch-Id")))
                        + "\n",
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
        return new Response(response.statusCode(), body, response);
    }

    static String verifiedStaffToken(Response response, StaffActor actor, UUID branch)
            throws Exception {
        assertThat(response.status())
                .as("actual public Gateway to Auth staff login")
                .isEqualTo(200);
        JsonNode data = response.body().path("data");
        assertThat(data.path("userId").asText()).isEqualTo(actor.user().toString());
        assertThat(data.path("tenantId").asText()).isEqualTo(actor.tenant().toString());
        String bearer = data.path("accessToken").asText();
        assertThat(bearer).isNotBlank();
        var signed = SignedJWT.parse(bearer);
        var jwks =
                HTTP.send(
                        HttpRequest.newBuilder(
                                        URI.create(
                                                "http://127.0.0.1:"
                                                        + AUTH.getFirst()
                                                        + "/.well-known/jwks.json"))
                                .timeout(Duration.ofSeconds(5))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(jwks.statusCode()).isEqualTo(200);
        var key = JWKSet.parse(jwks.body()).getKeyByKeyId(signed.getHeader().getKeyID());
        assertThat(key).as("key from trusted actual Auth JWKS").isNotNull();
        assertThat(signed.getHeader().getAlgorithm().getName()).isEqualTo("RS256");
        assertThat(signed.verify(new RSASSAVerifier(key.toRSAKey()))).isTrue();
        var claims = signed.getJWTClaimsSet();
        assertThat(claims.getIssuer()).isEqualTo("bf-auth-service");
        assertThat(claims.getAudience()).contains("bf-table-ws");
        assertThat(claims.getExpirationTime().toInstant()).isAfter(Instant.now());
        assertThat(claims.getSubject()).isEqualTo(actor.user().toString());
        assertThat(claims.getStringClaim("tenant_id")).isEqualTo(actor.tenant().toString());
        assertThat(claims.getStringClaim("branch_id")).isEqualTo(branch.toString());
        assertThat(claims.getStringClaim("username")).isEqualTo(actor.username());
        assertThat(claims.getStringClaim("role")).isEqualTo(actor.role());
        assertThat(claims.getStringListClaim("roles")).containsExactly(actor.role());
        return bearer;
    }

    static void deniedStaffLogin(Response response) {
        assertThat(response.status())
                .as("application rejection, never infrastructure failure or rate limiting")
                .isBetween(400, 499)
                .isNotEqualTo(429);
        assertThat(response.body().findValues("accessToken"))
                .as("no JWT issued on rejection")
                .isEmpty();
    }

    // L06-V1: existing persisted password hashing and real RSA issuance, with no prior bearer.
    @Test
    void staffPublicLoginIssuesPersistedIdentityThroughActualProviders() throws Exception {
        var actor = staffActor();
        String hash =
                fixture.root.queryForObject(
                        "select password_hash from " + fixture.schema + ".users where id=?",
                        String.class,
                        actor.user());
        assertThat(hash).isNotEqualTo(actor.pin());
        verifiedStaffToken(
                staffLogin(
                        GATEWAY.getFirst(),
                        actor.username(),
                        actor.pin(),
                        staffContext(actor.tenant(), actor.branch())),
                actor,
                actor.branch());
    }

    // L06-V2: identical usernames are separate credential namespaces, not authentication by
    // selector.
    @Test
    void staffSameUsernameCredentialsRemainIsolatedAcrossTenants() throws Exception {
        var first = staffActor();
        UUID tenant = staffTenant();
        var second =
                staffActor(tenant, staffBranch(tenant, true), first.username(), "5678", "CASHIER");
        deniedStaffLogin(
                staffLogin(
                        GATEWAY.getFirst(),
                        first.username(),
                        first.pin(),
                        staffContext(second.tenant(), second.branch())));
        deniedStaffLogin(
                staffLogin(
                        GATEWAY.getLast(),
                        second.username(),
                        second.pin(),
                        staffContext(first.tenant(), first.branch())));
        verifiedStaffToken(
                staffLogin(
                        GATEWAY.getFirst(),
                        first.username(),
                        first.pin(),
                        staffContext(first.tenant(), first.branch())),
                first,
                first.branch());
        verifiedStaffToken(
                staffLogin(
                        GATEWAY.getLast(),
                        second.username(),
                        second.pin(),
                        staffContext(second.tenant(), second.branch())),
                second,
                second.branch());
    }

    // L06-V3: client identity/internal headers cannot replace persisted credentials or roles.
    @Test
    void staffSpoofedIdentityHeadersNeverEstablishAuthority() throws Exception {
        var actor = staffActor();
        var headers = staffContext(actor.tenant(), actor.branch());
        headers.put("X-Internal-Secret", token());
        headers.put("X-User-Id", UUID.randomUUID().toString());
        headers.put("X-User-Role", "SUPER_ADMIN");
        headers.put("X-User-Name", "forged_platform_actor");
        deniedStaffLogin(staffLogin(GATEWAY.getFirst(), actor.username(), "0000", headers));
        verifiedStaffToken(
                staffLogin(GATEWAY.getLast(), actor.username(), actor.pin(), headers),
                actor,
                actor.branch());
    }

    // L06-V4: assert existing assigned/context/default/single rules without inventing branch
    // policy.
    @Test
    void staffAssignedAndUnassignedBranchSelectionStaysTenantBound() throws Exception {
        var actor = staffActor();
        UUID alternate = staffBranch(actor.tenant(), false);
        UUID foreignTenant = staffTenant();
        UUID foreignBranch = staffBranch(foreignTenant, true);
        deniedStaffLogin(
                staffLogin(
                        GATEWAY.getFirst(),
                        actor.username(),
                        actor.pin(),
                        staffContext(actor.tenant(), alternate)));
        deniedStaffLogin(
                staffLogin(
                        GATEWAY.getLast(),
                        actor.username(),
                        actor.pin(),
                        staffContext(actor.tenant(), foreignBranch)));
        verifiedStaffToken(
                staffLogin(
                        GATEWAY.getFirst(),
                        actor.username(),
                        actor.pin(),
                        staffContext(actor.tenant(), null)),
                actor,
                actor.branch());
        var unassigned = staffActor(actor.tenant(), null, "unassigned_staff", "5678", "CASHIER");
        verifiedStaffToken(
                staffLogin(
                        GATEWAY.getLast(),
                        unassigned.username(),
                        unassigned.pin(),
                        staffContext(actor.tenant(), alternate)),
                unassigned,
                alternate);
        verifiedStaffToken(
                staffLogin(
                        GATEWAY.getFirst(),
                        unassigned.username(),
                        unassigned.pin(),
                        staffContext(actor.tenant(), null)),
                unassigned,
                actor.branch());
        // A foreign selector is ignored by current issuance and falls back to the tenant default.
        verifiedStaffToken(
                staffLogin(
                        GATEWAY.getLast(),
                        unassigned.username(),
                        unassigned.pin(),
                        staffContext(actor.tenant(), foreignBranch)),
                unassigned,
                actor.branch());
        UUID singleTenant = staffTenant();
        UUID singleBranch = staffBranch(singleTenant, false);
        var single = staffActor(singleTenant, null, "single_staff", "5678", "CASHIER");
        verifiedStaffToken(
                staffLogin(
                        GATEWAY.getFirst(),
                        single.username(),
                        single.pin(),
                        staffContext(singleTenant, null)),
                single,
                singleBranch);
    }

    // L06-V5: status families only; no new error-code contract is asserted.
    @Test
    void staffInvalidCredentialsAndContextsNeverIssueTokens() throws Exception {
        var actor = staffActor();
        var context = staffContext(actor.tenant(), actor.branch());
        deniedStaffLogin(staffLogin(GATEWAY.getFirst(), actor.username(), "0000", context));
        deniedStaffLogin(staffLogin(GATEWAY.getLast(), "unknown_staff", actor.pin(), context));
        fixture.root.update(
                "update " + fixture.schema + ".users set status='INACTIVE' where id=?",
                actor.user());
        deniedStaffLogin(staffLogin(GATEWAY.getFirst(), actor.username(), actor.pin(), context));
        fixture.root.update(
                "update " + fixture.schema + ".users set status='ACTIVE' where id=?", actor.user());
        fixture.root.update(
                "update " + fixture.schema + ".tenants set status='INACTIVE' where id=?",
                actor.tenant());
        deniedStaffLogin(staffLogin(GATEWAY.getLast(), actor.username(), actor.pin(), context));
        fixture.root.update(
                "update " + fixture.schema + ".tenants set status='ACTIVE' where id=?",
                actor.tenant());
        deniedStaffLogin(
                staffLogin(
                        GATEWAY.getFirst(),
                        actor.username(),
                        actor.pin(),
                        staffContext(UUID.randomUUID(), null)));
        deniedStaffLogin(staffLogin(GATEWAY.getLast(), actor.username(), actor.pin(), Map.of()));
        deniedStaffLogin(
                staffLogin(
                        GATEWAY.getFirst(),
                        actor.username(),
                        actor.pin(),
                        Map.of("X-Tenant-Id", "malformed")));
        deniedStaffLogin(
                staffLogin(
                        GATEWAY.getLast(),
                        actor.username(),
                        actor.pin(),
                        Map.of(
                                "X-Tenant-Id",
                                actor.tenant().toString(),
                                "X-Branch-Id",
                                "malformed")));
        deniedStaffLogin(staffLogin(GATEWAY.getFirst(), actor.username(), "invalid", context));
        verifiedStaffToken(
                staffLogin(GATEWAY.getLast(), actor.username(), actor.pin(), context),
                actor,
                actor.branch());
    }

    static UUID staffApproval(StaffActor actor) {
        UUID id = UUID.randomUUID();
        fixture.root.update(
                "insert into "
                        + fixture.schema
                        + ".receipt_approvals(request_id,tenant_id,branch_id,action_type,target_id,"
                        + "fingerprint,requested_by,approved_by,reason)"
                        + " values (?,?,?,'RECEIPT_ADJUST',?,?,?,?,?)",
                id,
                actor.tenant(),
                actor.branch(),
                UUID.randomUUID(),
                "a".repeat(64),
                actor.user(),
                actor.user(),
                "Owned read-scope fixture");
        return id;
    }

    static Response staffApprovalRead(String bearer, UUID approval, Map<String, String> headers)
            throws Exception {
        var request =
                HttpRequest.newBuilder(
                                URI.create(
                                        "http://127.0.0.1:"
                                                + GATEWAY.getFirst()
                                                + "/api/v1/auth/receipt-approvals/"
                                                + approval))
                        .timeout(Duration.ofSeconds(10))
                        .header("Authorization", "Bearer " + bearer);
        headers.forEach(request::header);
        var response = HTTP.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(), JSON.readTree(response.body()), response);
    }

    // L06-V6: positive controls establish both resources exist on the actual protected route.
    @Test
    void staffAuthenticatedFollowupCannotReadForeignTenantViaSpoofing() throws Exception {
        var first = staffActor();
        var second = staffActor();
        String firstToken =
                verifiedStaffToken(
                        staffLogin(
                                GATEWAY.getFirst(),
                                first.username(),
                                first.pin(),
                                staffContext(first.tenant(), first.branch())),
                        first,
                        first.branch());
        String secondToken =
                verifiedStaffToken(
                        staffLogin(
                                GATEWAY.getLast(),
                                second.username(),
                                second.pin(),
                                staffContext(second.tenant(), second.branch())),
                        second,
                        second.branch());
        UUID own = staffApproval(first), foreign = staffApproval(second);
        assertThat(staffApprovalRead(firstToken, own, Map.of()).status()).isEqualTo(200);
        assertThat(staffApprovalRead(secondToken, foreign, Map.of()).status()).isEqualTo(200);
        var forged = staffContext(second.tenant(), second.branch());
        forged.put("X-User-Id", second.user().toString());
        forged.put("X-User-Role", "SUPER_ADMIN");
        forged.put("X-User-Name", second.username());
        forged.put("X-Internal-Secret", token());
        var ownRead = staffApprovalRead(firstToken, own, forged);
        assertThat(ownRead.status()).isEqualTo(200);
        assertThat(ownRead.body().path("data").path("tenantId").asText())
                .isEqualTo(first.tenant().toString());
        assertThat(ownRead.body().path("data").path("branchId").asText())
                .isEqualTo(first.branch().toString());
        var denied = staffApprovalRead(firstToken, foreign, forged);
        assertThat(denied.status()).isBetween(400, 499).isNotEqualTo(429);
        assertThat(
                        denied.body().path("data").isNull()
                                || denied.body().path("data").isMissingNode())
                .isTrue();
    }

    @Test
    void registrationRequiresProofAndRejectsForeignPendingAccounts() throws Exception {
        var a = account();
        var b = account();
        int before = count("tenants");
        var body = store(b, "qa-" + UUID.randomUUID().toString().substring(0, 12));
        assertThat(post(GATEWAY.getFirst(), "/api/v1/auth/registration/store", body, null).status())
                .isEqualTo(401);
        assertThat(
                        post(
                                        GATEWAY.getLast(),
                                        "/api/v1/auth/registration/store",
                                        body,
                                        a.path("registrationProof").asText())
                                .status())
                .isEqualTo(401);
        assertThat(count("tenants")).isEqualTo(before);
        assertThat(
                        fixture.root.queryForObject(
                                "select status from " + fixture.schema + ".users where id=?",
                                String.class,
                                UUID.fromString(b.path("userId").asText())))
                .isEqualTo("PENDING_STORE");
    }

    @Test
    void actualTwoReplicaOnboardingAndLostAckReplayHaveOneCommittedEffect() throws Exception {
        var account = account();
        String proof = account.path("registrationProof").asText();
        var body = store(account, "qa-" + UUID.randomUUID().toString().substring(0, 12));
        int before = count("tenants");
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var a =
                    executor.submit(
                            () -> {
                                barrier.await();
                                return post(
                                        GATEWAY.getFirst(),
                                        "/api/v1/auth/registration/store",
                                        body,
                                        proof);
                            });
            var b =
                    executor.submit(
                            () -> {
                                barrier.await();
                                return post(
                                        GATEWAY.getLast(),
                                        "/api/v1/auth/registration/store",
                                        body,
                                        proof);
                            });
            var first = a.get(30, TimeUnit.SECONDS);
            var second = b.get(30, TimeUnit.SECONDS);
            assertThat(first.status()).isEqualTo(201);
            assertThat(second.status()).isEqualTo(201);
            assertThat(first.raw().headers().firstValue("Cache-Control")).contains("no-store");
            assertThat(second.raw().headers().firstValue("Cache-Control")).contains("no-store");
            assertThat(first.body().path("data")).isEqualTo(second.body().path("data"));
            assertThat(first.body().toString())
                    .doesNotContain(proof, body.get("password").toString());
        }
        assertThat(count("tenants")).isEqualTo(before + 1);
        UUID owner = UUID.fromString(account.path("userId").asText());
        var row =
                fixture.root.queryForMap(
                        "select tenant_id,status,role_code,password_hash from "
                                + fixture.schema
                                + ".users where id=?",
                        owner);
        assertThat(row.get("status")).isEqualTo("ACTIVE");
        assertThat(row.get("role_code")).isEqualTo("OWNER");
        assertThat(
                        fixture.root.queryForObject(
                                "select count(*) from "
                                        + fixture.schema
                                        + ".branches where tenant_id=? and is_default",
                                Integer.class,
                                row.get("tenant_id")))
                .isEqualTo(1);
        assertThat(
                        fixture.root.queryForObject(
                                "select count(*) from "
                                        + fixture.schema
                                        + ".user_roles where user_id=? and tenant_id=?",
                                Integer.class,
                                owner,
                                row.get("tenant_id")))
                .isEqualTo(1);
        var conflict = new HashMap<>(body);
        conflict.put("password", "different-fixture-password");
        assertThat(
                        post(GATEWAY.getFirst(), "/api/v1/auth/registration/store", conflict, proof)
                                .status())
                .isEqualTo(409);
        assertThat(
                        post(
                                        GATEWAY.getFirst(),
                                        "/api/v1/auth/registration/store",
                                        store(account, "second-store"),
                                        null)
                                .status())
                .isEqualTo(401);
    }

    @Test
    void foreignActiveLockedStaffAndAdminAccountsCannotBeMutated() throws Exception {
        var account = account();
        String proof = account.path("registrationProof").asText();
        int before = count("tenants");
        for (String status : List.of("ACTIVE", "LOCKED", "INACTIVE")) {
            UUID foreign = fixture.pending();
            fixture.root.update(
                    "update "
                            + fixture.schema
                            + ".users set status=?,role_code='CASHIER' where id=?",
                    status,
                    foreign);
            var body = new HashMap<>(store(account, "foreign-store"));
            body.put("userId", foreign.toString());
            assertThat(
                            post(GATEWAY.getFirst(), "/api/v1/auth/registration/store", body, proof)
                                    .status())
                    .isEqualTo(401);
            assertThat(
                            fixture.root.queryForObject(
                                    "select status from " + fixture.schema + ".users where id=?",
                                    String.class,
                                    foreign))
                    .isEqualTo(status);
        }
        UUID foreign = fixture.pending();
        fixture.root.update(
                "update "
                        + fixture.schema
                        + ".users set role_code='SUPER_ADMIN',status='ACTIVE' where id=?",
                foreign);
        var body = new HashMap<>(store(account, "foreign-admin"));
        body.put("userId", foreign.toString());
        assertThat(post(GATEWAY.getLast(), "/api/v1/auth/registration/store", body, proof).status())
                .isEqualTo(401);
        assertThat(
                        fixture.root.queryForObject(
                                "select role_code from " + fixture.schema + ".users where id=?",
                                String.class,
                                foreign))
                .isEqualTo("SUPER_ADMIN");
        assertThat(count("tenants")).isEqualTo(before);
    }

    @Test
    void expiryRevisionAndRollbackRejectWithoutPartialStore() throws Exception {
        var expired = account();
        var body = store(expired, "expired-store");
        String proof = expired.path("registrationProof").asText();
        fixture.root.update(
                "update "
                        + fixture.schema
                        + ".auth_identity_challenges set created_at=clock_timestamp()-interval '2"
                        + " hours',expires_at=clock_timestamp()-interval '1 hour' where user_id=?",
                UUID.fromString(expired.path("userId").asText()));
        assertThat(
                        post(GATEWAY.getFirst(), "/api/v1/auth/registration/store", body, proof)
                                .status())
                .isEqualTo(401);
        var changed = account();
        UUID actor = UUID.fromString(changed.path("userId").asText());
        fixture.root.update(
                "update " + fixture.schema + ".users set status='LOCKED' where id=?", actor);
        fixture.root.update(
                "update " + fixture.schema + ".users set status='PENDING_STORE' where id=?", actor);
        assertThat(
                        post(
                                        GATEWAY.getLast(),
                                        "/api/v1/auth/registration/store",
                                        store(changed, "changed-store"),
                                        changed.path("registrationProof").asText())
                                .status())
                .isEqualTo(409);
        var rollback = account();
        int before = count("tenants");
        fixture.root.execute(
                "create function "
                        + fixture.schema
                        + ".reject_qa_branch() returns trigger language plpgsql as $$ begin raise"
                        + " exception 'owned fixture rejection'; end $$");
        fixture.root.execute(
                "create trigger reject_qa_branch before insert on "
                        + fixture.schema
                        + ".branches for each row execute function "
                        + fixture.schema
                        + ".reject_qa_branch()");
        try {
            assertThat(
                            post(
                                            GATEWAY.getFirst(),
                                            "/api/v1/auth/registration/store",
                                            store(rollback, "rollback-store"),
                                            rollback.path("registrationProof").asText())
                                    .status())
                    .isEqualTo(503);
        } finally {
            fixture.root.execute(
                    "drop trigger reject_qa_branch on " + fixture.schema + ".branches");
        }
        assertThat(count("tenants")).isEqualTo(before);
        assertThat(
                        fixture.root.queryForObject(
                                "select consumed_at is null from "
                                        + fixture.schema
                                        + ".auth_identity_challenges where user_id=?",
                                Boolean.class,
                                UUID.fromString(rollback.path("userId").asText())))
                .isTrue();
    }

    @Test
    void duplicateCodeDoesNotConsumeProofOrLosePendingIdentity() throws Exception {
        var first = account();
        String code = "qa-" + UUID.randomUUID().toString().substring(0, 12);
        assertThat(
                        post(
                                        GATEWAY.getFirst(),
                                        "/api/v1/auth/registration/store",
                                        store(first, code),
                                        first.path("registrationProof").asText())
                                .status())
                .isEqualTo(201);
        var second = account();
        String proof = second.path("registrationProof").asText();
        assertThat(
                        post(
                                        GATEWAY.getLast(),
                                        "/api/v1/auth/registration/store",
                                        store(second, code),
                                        proof)
                                .status())
                .isEqualTo(409);
        UUID actor = UUID.fromString(second.path("userId").asText());
        assertThat(
                        fixture.root.queryForObject(
                                "select status from " + fixture.schema + ".users where id=?",
                                String.class,
                                actor))
                .isEqualTo("PENDING_STORE");
        assertThat(
                        fixture.root.queryForObject(
                                "select consumed_at is null from "
                                        + fixture.schema
                                        + ".auth_identity_challenges where user_id=?",
                                Boolean.class,
                                actor))
                .isTrue();
        assertThat(
                        post(
                                        GATEWAY.getFirst(),
                                        "/api/v1/auth/registration/store",
                                        store(second, code + "-ok"),
                                        proof)
                                .status())
                .isEqualTo(201);
    }

    @Test
    void committedReceiptExpiresAndNeverAuthorizesAnotherStore() throws Exception {
        var actor = account();
        String proof = actor.path("registrationProof").asText();
        var body = store(actor, "qa-" + UUID.randomUUID().toString().substring(0, 12));
        assertThat(
                        post(GATEWAY.getFirst(), "/api/v1/auth/registration/store", body, proof)
                                .status())
                .isEqualTo(201);
        int before = count("tenants");
        fixture.root.update(
                "update "
                        + fixture.schema
                        + ".auth_identity_challenges set created_at=clock_timestamp()-interval '2"
                        + " hours',expires_at=clock_timestamp()-interval '1 hour' where user_id=?",
                UUID.fromString(actor.path("userId").asText()));
        assertThat(post(GATEWAY.getLast(), "/api/v1/auth/registration/store", body, proof).status())
                .isEqualTo(401);
        assertThat(count("tenants")).isEqualTo(before);
    }

    @Test
    void directAuthAndSpoofedHeadersCannotReplaceTheProof() throws Exception {
        var actor = account();
        var body = store(actor, "qa-" + UUID.randomUUID().toString().substring(0, 12));
        int before = count("tenants");
        assertThat(post(AUTH.getFirst(), "/api/v1/auth/registration/store", body, null).status())
                .isEqualTo(401);
        var response =
                HTTP.send(
                        HttpRequest.newBuilder(
                                        URI.create(
                                                "http://127.0.0.1:"
                                                        + GATEWAY.getFirst()
                                                        + "/api/v1/auth/registration/store"))
                                .header("Content-Type", "application/json")
                                .header("X-User-Id", actor.path("userId").asText())
                                .header("X-User-Role", "SUPER_ADMIN")
                                .header("X-Internal-Secret", token())
                                .header("X-Tenant-Id", UUID.randomUUID().toString())
                                .POST(
                                        HttpRequest.BodyPublishers.ofString(
                                                JSON.writeValueAsString(body)))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(count("tenants")).isEqualTo(before);
    }

    @Test
    void proofStorageFailureRollsBackTheFirstStep() throws Exception {
        int before = count("users");
        fixture.root.execute(
                "create function "
                        + fixture.schema
                        + ".reject_qa_proof() returns trigger language plpgsql as $$ begin raise"
                        + " exception 'owned fixture rejection'; end $$");
        fixture.root.execute(
                "create trigger reject_qa_proof before insert on "
                        + fixture.schema
                        + ".auth_identity_challenges for each row execute function "
                        + fixture.schema
                        + ".reject_qa_proof()");
        try {
            String id = UUID.randomUUID().toString();
            assertThat(
                            post(
                                            GATEWAY.getFirst(),
                                            "/api/v1/auth/registration/account",
                                            Map.of(
                                                    "fullName",
                                                    "Fixture",
                                                    "phone",
                                                    "090"
                                                            + String.format(
                                                                    "%07d",
                                                                    Math.abs(
                                                                            UUID.randomUUID()
                                                                                            .getLeastSignificantBits()
                                                                                    % 10000000)),
                                                    "email",
                                                    id + "@example.invalid"),
                                            null)
                                    .status())
                    .isEqualTo(503);
        } finally {
            fixture.root.execute(
                    "drop trigger reject_qa_proof on "
                            + fixture.schema
                            + ".auth_identity_challenges");
        }
        assertThat(count("users")).isEqualTo(before);
    }

    @Test
    void ownerLoginSwitchAndRealJwksRemainCompatible() throws Exception {
        var actor = account();
        var body = store(actor, "qa-" + UUID.randomUUID().toString().substring(0, 12));
        var created =
                post(
                        GATEWAY.getFirst(),
                        "/api/v1/auth/registration/store",
                        body,
                        actor.path("registrationProof").asText());
        assertThat(created.status()).isEqualTo(201);
        var login =
                post(
                        GATEWAY.getLast(),
                        "/api/v1/auth/login",
                        Map.of(
                                "email",
                                actor.path("email").asText(),
                                "password",
                                body.get("password")),
                        null);
        assertThat(login.status()).isEqualTo(200);
        String jwt = login.body().path("data").path("accessToken").asText();
        CANARIES.add(jwt);
        var jwks =
                HTTP.send(
                        HttpRequest.newBuilder(
                                        URI.create(
                                                "http://127.0.0.1:"
                                                        + GATEWAY.getFirst()
                                                        + "/.well-known/jwks.json"))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        // The canonical public JWKS also exists through the Auth API route.
        if (jwks.statusCode() != 200) {
            jwks =
                    HTTP.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    "http://127.0.0.1:"
                                                            + GATEWAY.getFirst()
                                                            + "/api/v1/auth/.well-known/jwks.json"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
        }
        assertThat(jwks.statusCode()).isEqualTo(200);
        var signed = SignedJWT.parse(jwt);
        var key = JWKSet.parse(jwks.body()).getKeys().getFirst().toRSAKey();
        assertThat(signed.verify(new RSASSAVerifier(key))).isTrue();
        assertThat(signed.getJWTClaimsSet().getStringClaim("role")).isEqualTo("OWNER");
        UUID foreign = staffTenant();
        for (UUID outside : List.of(foreign, UUID.randomUUID())) {
            var denied = HTTP.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + GATEWAY.getFirst()
                                    + "/api/v1/auth/switch-tenant"))
                            .timeout(Duration.ofSeconds(65))
                            .header("Content-Type", "application/json")
                            .header("Authorization", "Bearer " + jwt)
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    JSON.writeValueAsString(Map.of("tenantId", outside))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(denied.statusCode()).isEqualTo(403);
            assertThat(denied.body()).doesNotContain("Owned staff verification", outside.toString(), "accessToken");
        }
        var switched =
                HTTP.send(
                        HttpRequest.newBuilder(
                                        URI.create(
                                                "http://127.0.0.1:"
                                                        + GATEWAY.getFirst()
                                                        + "/api/v1/auth/switch-tenant"))
                                .header("Content-Type", "application/json")
                                .header("Authorization", "Bearer " + jwt)
                                .POST(
                                        HttpRequest.BodyPublishers.ofString(
                                                JSON.writeValueAsString(
                                                        Map.of(
                                                                "tenantId",
                                                                created.body()
                                                                        .path("data")
                                                                        .path("tenantId")
                                                                        .asText()))))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(switched.statusCode()).isEqualTo(200);
        CANARIES.add(JSON.readTree(switched.body()).path("data").path("accessToken").asText());
        verifyOwnerMfaLifecycle(GATEWAY, actor.path("email").asText(), body.get("password"), jwt);
    }

    private static void verifyOwnerMfaLifecycle(List<Integer> ports, String email, Object password, String initialJwt)
            throws Exception {
        int first = ports.getFirst();
        int second = ports.getLast();
        var credentials = Map.of("email", email, "password", password);
        var enrollment = ownerMfa(first, "enrollment", Map.of("password", password), initialJwt);
        assertThat(enrollment.status()).isEqualTo(200);
        var provision = enrollment.body().path("data");
        String secret = provision.path("secret").asText();
        var confirmBody = Map.of("enrollmentToken", provision.path("enrollmentToken").asText(),
                "code", currentCode(secret));
        var confirmed = ownerMfa(second, "enrollment/confirm", confirmBody, initialJwt);
        assertThat(confirmed.status()).isEqualTo(200);
        var backup = confirmed.body().path("data").path("backupCodes");
        assertThat(backup).hasSize(8);
        assertThat(ownerMfa(first, "enrollment/confirm", confirmBody, initialJwt).status()).isEqualTo(401);
        assertThat(post(first, "/api/v1/auth/login", credentials, null).status()).isEqualTo(409);

        var login = ownerMfa(first, "login", credentials, null);
        assertChallenge(login, "MFA_REQUIRED");
        String challenge = login.body().path("data").path("challengeToken").asText();
        var verified = ownerMfa(second, "verify", Map.of("challengeToken", challenge, "code", currentCode(secret)), null);
        assertThat(verified.status()).isEqualTo(200);
        assertThat(verified.body().path("data").has("refreshToken")).isFalse();
        String signedJwt = verified.body().path("data").path("accessToken").asText();
        assertThat(signedJwt).isNotBlank();

        var reauth = ownerMfa(first, "login", credentials, null);
        assertChallenge(reauth, "MFA_REQUIRED");
        String reauthToken = reauth.body().path("data").path("challengeToken").asText();
        String consumedCode = backup.get(0).asText();
        var recovery = ownerMfa(second, "recovery", Map.of("challengeToken", reauthToken, "backupCode", consumedCode), null);
        assertChallenge(recovery, "MFA_REENROLL_REQUIRED");
        assertThat(ownerMfa(first, "enrollment", Map.of("password", password), signedJwt).status()).isEqualTo(401);
        assertThat(ownerMfa(first, "recovery", Map.of("challengeToken", reauthToken, "backupCode", consumedCode), null)
                .status()).isEqualTo(401);

        var next = ownerMfa(first, "re-enrollment",
                Map.of("challengeToken", recovery.body().path("data").path("challengeToken").asText()), null);
        assertThat(next.status()).isEqualTo(200);
        String newSecret = next.body().path("data").path("secret").asText();
        var replacement = ownerMfa(second, "re-enrollment/confirm",
                Map.of("enrollmentToken", next.body().path("data").path("enrollmentToken").asText(),
                        "code", currentCode(newSecret)), null);
        assertThat(replacement.status()).isEqualTo(200);
        assertThat(replacement.body().path("data").path("backupCodes")).hasSize(8);

        var nextLogin = ownerMfa(first, "login", credentials, null);
        assertChallenge(nextLogin, "MFA_REQUIRED");
        var nextVerified = ownerMfa(second, "verify",
                Map.of("challengeToken", nextLogin.body().path("data").path("challengeToken").asText(),
                        "code", currentCode(newSecret)), null);
        assertThat(nextVerified.status()).isEqualTo(200);
        assertThat(nextVerified.body().path("data").path("accessToken").asText()).isNotBlank();
    }

    private static void assertChallenge(Response response, String state) {
        assertThat(response.status()).isEqualTo(200);
        var body = response.body().path("data");
        assertThat(body.path("status").asText()).isEqualTo(state);
        assertThat(body.hasNonNull("accessToken")).isFalse();
        assertThat(body.hasNonNull("refreshToken")).isFalse();
        assertThat(response.raw().headers().allValues("Set-Cookie")).isEmpty();
    }

    private static Response ownerMfa(int port, String operation, Map<String, ?> fields, String bearer)
            throws Exception {
        for (String field : List.of("password", "challengeToken", "enrollmentToken", "backupCode")) {
            if (fields.get(field) instanceof String secret) {
                CANARIES.add(secret);
            }
        }
        if (fields.get("code") instanceof String code) {
            CANARIES.add("\"code\":\"" + code + "\"");
            CANARIES.add("code=" + code);
        }
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/auth/owner-mfa/" + operation))
                .timeout(Duration.ofSeconds(65))
                .header("Content-Type", "application/json");
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        var response = HTTP.send(request.POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(fields)))
                .build(), HttpResponse.BodyHandlers.ofString());
        var parsed = JSON.readTree(response.body());
        var data = parsed.path("data");
        for (String field : List.of("accessToken", "challengeToken", "enrollmentToken", "secret", "otpAuthUri")) {
            if (data.path(field).isTextual()) {
                CANARIES.add(data.path(field).asText());
            }
        }
        data.path("backupCodes").forEach(node -> CANARIES.add(node.asText()));
        return new Response(response.statusCode(), parsed, response);
    }

    private static String currentCode(String secret) {
        return TOTP.generateCode(secret, Instant.now().getEpochSecond());
    }

    record Admin(UUID id, String username, String password, String secret) {
        @Override
        public String toString() {
            return "QaAdmin[REDACTED]";
        }
    }

    static Path mfaKeys;
    static final Map<String, String> KEYSET = new HashMap<>();
    static final TotpServiceImpl TOTP = new TotpServiceImpl();

    static void writeKeys(String active, boolean retainFirst) throws Exception {
        var selected = new HashMap<>(KEYSET);
        if (!retainFirst) {
            selected.remove("first");
        }
        Path next = mfaKeys.resolveSibling("qa-mfa.next");
        Files.writeString(
                next, JSON.writeValueAsString(Map.of("activeKeyId", active, "keys", selected)));
        Files.move(
                next, mfaKeys, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static Admin admin(boolean enabled) {
        UUID actor = fixture.pending();
        String password = token(), secret = enabled ? TOTP.generateSecret() : null;
        String username = "admin" + actor.toString().replace("-", "");
        CANARIES.add(password);
        if (secret != null) {
            CANARIES.add(secret);
        }
        fixture.root.update(
                """
                UPDATE %s.users SET username=?, email=?, password_hash=?, role_code='SUPER_ADMIN',
                    status='ACTIVE', two_factor_enabled=?, two_factor_secret=? WHERE id=?
                """
                        .formatted(fixture.schema),
                username,
                username + "@example.invalid",
                new BCryptPasswordEncoder().encode(password),
                enabled,
                secret,
                actor);
        return new Admin(actor, username, password, secret);
    }

    static UUID authorizeBootstrap(Admin admin) {
        UUID grant = UUID.randomUUID();
        fixture.root.update(
                "insert into "
                        + fixture.schema
                        + ".auth_mfa_bootstrap_authorizations(id,user_id,security_revision,approval_reference,expires_at)"
                        + " values (?,?,?,'Owned QA authorization',clock_timestamp()+interval '15"
                        + " minutes')",
                grant,
                admin.id(),
                fixture.revision(admin.id()));
        return grant;
    }

    static String loginMfa(Admin admin, int replica) throws Exception {
        var result =
                post(
                        GATEWAY.get(replica),
                        "/api/v1/platform/auth/login",
                        Map.of("usernameOrEmail", admin.username(), "password", admin.password()),
                        null);
        assertThat(result.status()).isEqualTo(200);
        assertThat(result.raw().headers().firstValue("Cache-Control")).contains("no-store");
        return result.body().path("data").path("tempToken").asText();
    }

    static String code(String secret) {
        return TOTP.generateCode(secret, Instant.now().getEpochSecond());
    }

    static String incorrect(String secret) {
        int candidate = 0;
        while (TOTP.verifyCode(secret, String.format("%06d", candidate))) {
            candidate++;
        }
        return String.format("%06d", candidate);
    }

    static Response verifyMfa(String proof, String code, int replica) throws Exception {
        return post(
                GATEWAY.get(replica),
                "/api/v1/platform/auth/verify-2fa",
                Map.of("tempToken", proof, "code", code),
                null);
    }

    static String setupMfa(String proof, int replica) throws Exception {
        var setup =
                post(
                        GATEWAY.get(replica),
                        "/api/v1/platform/auth/2fa/setup",
                        Map.of("tempToken", proof),
                        null);
        assertThat(setup.status()).isEqualTo(200);
        return setup.body().path("data").path("secret").asText();
    }

    static int audits(Admin admin) {
        return fixture.root.queryForObject(
                "select count(*) from " + fixture.schema + ".platform_audit_logs where admin_id=?",
                Integer.class,
                admin.id());
    }

    static void noJwt(Response response) {
        assertThat(response.body().path("data").has("accessToken")).isFalse();
    }

    @Test
    void mfaPendingSetupRetryExpiresAfterBootstrapGrantLockWait() throws Exception {
        Admin admin = admin(false);
        UUID grant = authorizeBootstrap(admin);
        String proof = loginMfa(admin, 0);
        setupMfa(proof, 0);
        String pending =
                fixture.root.queryForObject(
                        "select pending_factor from "
                                + fixture.schema
                                + ".auth_mfa_challenges where user_id=?",
                        String.class,
                        admin.id());
        long revision = fixture.revision(admin.id());
        try (var lock = fixture.runtime.getDataSource().getConnection();
                var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            lock.setAutoCommit(false);
            try {
                try (var statement =
                        lock.prepareStatement(
                                "select id from auth_mfa_bootstrap_authorizations where id=? for"
                                        + " update")) {
                    statement.setObject(1, grant);
                    statement.executeQuery().close();
                }
                Instant deadline =
                        fixture.root
                                .queryForObject(
                                        "select clock_timestamp()+interval '5 seconds'",
                                        Timestamp.class)
                                .toInstant();
                fixture.root.update(
                        "update "
                                + fixture.schema
                                + ".auth_mfa_challenges set expires_at=? where user_id=?",
                        Timestamp.from(deadline),
                        admin.id());
                fixture.root.update(
                        "update "
                                + fixture.schema
                                + ".auth_mfa_episodes set expires_at=? where user_id=?",
                        Timestamp.from(deadline),
                        admin.id());
                var waiting =
                        executor.submit(
                                () ->
                                        post(
                                                GATEWAY.getLast(),
                                                "/api/v1/platform/auth/2fa/setup",
                                                Map.of("tempToken", proof),
                                                null));
                long timeout = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                boolean blocked = false;
                while (System.nanoTime() < timeout) {
                    if (fixture.root.queryForObject(
                                    "select count(*) from pg_stat_activity where usename=? and"
                                            + " wait_event_type='Lock' and query like"
                                            + " '%auth_mfa_bootstrap_authorizations%'",
                                    Integer.class, fixture.role)
                            > 0) {
                        blocked = true;
                        break;
                    }
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
                }
                assertThat(blocked)
                        .as("actual setup receiver waited on bootstrap grant lock")
                        .isTrue();
                assertThat(
                                fixture.root.queryForObject(
                                        "select clock_timestamp()<?",
                                        Boolean.class,
                                        Timestamp.from(deadline)))
                        .as("receiver reached grant lock before absolute deadline")
                        .isTrue();
                while (fixture.root.queryForObject(
                        "select clock_timestamp()<?", Boolean.class, Timestamp.from(deadline))) {
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
                }
                lock.commit();
                var denied = waiting.get(25, TimeUnit.SECONDS);
                assertThat(
                                denied.body().path("data").has("secret")
                                        || denied.body().path("data").has("qrCodeUri"))
                        .as("expired setup must not return secret or QR")
                        .isFalse();
                assertThat(denied.status()).isEqualTo(401);
                noJwt(denied);
            } finally {
                lock.rollback();
            }
        }
        assertThat(
                        fixture.root
                                .queryForObject(
                                        "select pending_factor from "
                                                + fixture.schema
                                                + ".auth_mfa_challenges where user_id=?",
                                        String.class,
                                        admin.id())
                                .equals(pending))
                .isTrue();
        assertThat(
                        fixture.root.queryForObject(
                                "select consumed_at is null from "
                                        + fixture.schema
                                        + ".auth_mfa_challenges where user_id=?",
                                Boolean.class,
                                admin.id()))
                .isTrue();
        assertThat(
                        fixture.root.queryForObject(
                                "select consumed_at is null from "
                                        + fixture.schema
                                        + ".auth_mfa_bootstrap_authorizations where id=?",
                                Boolean.class,
                                grant))
                .isTrue();
        assertThat(
                        fixture.root.queryForObject(
                                "select not two_factor_enabled and two_factor_secret is null from "
                                        + fixture.schema
                                        + ".users where id=?",
                                Boolean.class,
                                admin.id()))
                .isTrue();
        assertThat(
                        fixture.root.queryForObject(
                                "select count(*) from "
                                        + fixture.schema
                                        + ".auth_mfa_factors where user_id=?",
                                Integer.class,
                                admin.id()))
                .isZero();
        assertThat(fixture.revision(admin.id())).isEqualTo(revision);
        assertThat(audits(admin)).isZero();
    }

    @Test
    void mfaEmailFirstCollisionAndUsernameOnlyResolveTheCorrectAccount() throws Exception {
        Admin first = admin(true), second = admin(true);
        String shared = "collision-" + UUID.randomUUID() + "@example.invalid";
        fixture.root.update(
                "update " + fixture.schema + ".users set username=? where id=?",
                shared,
                second.id());
        fixture.root.update(
                "update " + fixture.schema + ".users set email=? where id=?", shared, first.id());
        var login =
                post(
                        GATEWAY.getFirst(),
                        "/api/v1/platform/auth/login",
                        Map.of("usernameOrEmail", shared, "password", first.password()),
                        null);
        assertThat(login.status()).isEqualTo(200);
        assertThat(login.body().path("data").path("setupRequired").asBoolean()).isFalse();
        String proof = login.body().path("data").path("tempToken").asText();
        assertThat(
                        fixture.root.queryForObject(
                                "select user_id from "
                                        + fixture.schema
                                        + ".auth_mfa_challenges where proof_hash=?",
                                UUID.class,
                                new IdentityProofs().hash(proof)))
                .isEqualTo(first.id());
        var wrong =
                post(
                        GATEWAY.getLast(),
                        "/api/v1/platform/auth/login",
                        Map.of("usernameOrEmail", shared, "password", second.password()),
                        null);
        assertThat(wrong.status()).isEqualTo(401);
        noJwt(wrong);
        var verified = verifyMfa(proof, code(first.secret()), 1);
        assertThat(verified.status()).isEqualTo(200);
        assertThat(
                        SignedJWT.parse(verified.body().path("data").path("accessToken").asText())
                                .getJWTClaimsSet()
                                .getSubject())
                .isEqualTo(first.id().toString());
        var usernameOnly = verifyMfa(loginMfa(first, 1), code(first.secret()), 0);
        assertThat(usernameOnly.status()).isEqualTo(200);
        assertThat(
                        SignedJWT.parse(
                                        usernameOnly
                                                .body()
                                                .path("data")
                                                .path("accessToken")
                                                .asText())
                                .getJWTClaimsSet()
                                .getSubject())
                .isEqualTo(first.id().toString());
        Admin secondByEmail =
                new Admin(
                        second.id(),
                        second.username() + "@example.invalid",
                        second.password(),
                        second.secret());
        var secondLogin = verifyMfa(loginMfa(secondByEmail, 0), code(second.secret()), 1);
        assertThat(secondLogin.status()).isEqualTo(200);
        assertThat(
                        SignedJWT.parse(
                                        secondLogin
                                                .body()
                                                .path("data")
                                                .path("accessToken")
                                                .asText())
                                .getJWTClaimsSet()
                                .getSubject())
                .isEqualTo(second.id().toString());
        assertThat(audits(first)).isEqualTo(2);
        assertThat(audits(second)).isEqualTo(1);
    }

    @Test
    void mfaPasswordStageCannotReplaceFactorAndExistingLoginWorks() throws Exception {
        Admin admin = admin(true);
        String proof = loginMfa(admin, 0);
        long revision = fixture.revision(admin.id());
        int before = audits(admin);
        var setup =
                post(
                        GATEWAY.getLast(),
                        "/api/v1/platform/auth/2fa/setup",
                        Map.of("tempToken", proof),
                        null);
        assertThat(setup.status()).isEqualTo(403);
        noJwt(setup);
        var enable =
                post(
                        GATEWAY.getFirst(),
                        "/api/v1/platform/auth/2fa/enable",
                        Map.of("tempToken", proof, "code", code(admin.secret())),
                        null);
        assertThat(enable.status()).isEqualTo(403);
        noJwt(enable);
        assertThat(fixture.revision(admin.id())).isEqualTo(revision);
        assertThat(audits(admin)).isEqualTo(before);
        var verified = verifyMfa(proof, code(admin.secret()), 1);
        assertThat(verified.status()).isEqualTo(200);
        assertThat(audits(admin)).isEqualTo(before + 1);
        String management = verified.body().path("data").path("accessToken").asText();
        var authorized =
                HTTP.send(
                        HttpRequest.newBuilder(
                                        URI.create(
                                                "http://127.0.0.1:"
                                                        + GATEWAY.getFirst()
                                                        + "/api/v1/platform/tenants"))
                                .header("Authorization", "Bearer " + management)
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(authorized.statusCode()).isEqualTo(200);
        assertThat(audits(admin)).isEqualTo(before + 2);
        assertThat(
                        fixture.root.queryForObject(
                                "select count(*) from "
                                        + fixture.schema
                                        + ".platform_audit_logs where admin_id=? and"
                                        + " action='SUPER_ADMIN_LOGIN'",
                                Integer.class,
                                admin.id()))
                .isEqualTo(1);
        assertThat(
                        fixture.root.queryForObject(
                                "select count(*) from "
                                        + fixture.schema
                                        + ".platform_audit_logs where admin_id=? and"
                                        + " action='TENANT_READ'",
                                Integer.class,
                                admin.id()))
                .isEqualTo(1);
        assertThat(verifyMfa(proof, code(admin.secret()), 0).status()).isEqualTo(401);
        assertThat(
                        fixture.root
                                .queryForObject(
                                        "select two_factor_secret from "
                                                + fixture.schema
                                                + ".users where id=?",
                                        String.class,
                                        admin.id())
                                .equals(admin.secret()))
                .isTrue();
    }

    @Test
    void mfaBootstrapIsExplicitAndNewFactorIsEncrypted() throws Exception {
        Admin admin = admin(false);
        assertThat(
                        post(
                                        GATEWAY.getFirst(),
                                        "/api/v1/platform/auth/login",
                                        Map.of(
                                                "usernameOrEmail",
                                                admin.username(),
                                                "password",
                                                admin.password()),
                                        null)
                                .status())
                .isEqualTo(403);
        UUID grant = authorizeBootstrap(admin);
        String proof = loginMfa(admin, 0);
        assertThat(verifyMfa(proof, "000000", 1).status()).isEqualTo(403);
        String secret = setupMfa(proof, 1);
        assertThat(setupMfa(proof, 0).equals(secret)).isTrue();
        String stored =
                fixture.root.queryForObject(
                        "select pending_factor from "
                                + fixture.schema
                                + ".auth_mfa_challenges where user_id=? and consumed_at is null",
                        String.class,
                        admin.id());
        assertThat(stored.contains(secret)).isFalse();
        assertThat(stored.startsWith("v1.")).isTrue();
        var enabled =
                post(
                        GATEWAY.getFirst(),
                        "/api/v1/platform/auth/2fa/enable",
                        Map.of("tempToken", proof, "code", code(secret)),
                        null);
        assertThat(enabled.status()).isEqualTo(200);
        assertThat(
                        fixture.root.queryForObject(
                                "select two_factor_enabled and two_factor_secret is null from "
                                        + fixture.schema
                                        + ".users where id=?",
                                Boolean.class,
                                admin.id()))
                .isTrue();
        assertThat(
                        fixture.root.queryForObject(
                                "select consumed_at is not null from "
                                        + fixture.schema
                                        + ".auth_mfa_bootstrap_authorizations where id=?",
                                Boolean.class,
                                grant))
                .isTrue();
        assertThat(
                        fixture.root
                                .queryForObject(
                                        "select ciphertext from "
                                                + fixture.schema
                                                + ".auth_mfa_factors where user_id=?",
                                        String.class,
                                        admin.id())
                                .contains(secret))
                .isFalse();
        assertThat(
                        post(
                                        GATEWAY.getLast(),
                                        "/api/v1/platform/auth/2fa/enable",
                                        Map.of("tempToken", proof, "code", code(secret)),
                                        null)
                                .status())
                .isEqualTo(401);
        assertThat(verifyMfa(loginMfa(admin, 1), code(secret), 0).status()).isEqualTo(200);
    }

    @Test
    void mfaChallengeChurnPreservesAccountBudgetAcrossInstances() throws Exception {
        Admin admin = admin(true);
        String first = loginMfa(admin, 0), bad = incorrect(admin.secret());
        var before =
                fixture.root.queryForMap(
                        "select episode_id,expires_at from "
                                + fixture.schema
                                + ".auth_mfa_episodes where user_id=?",
                        admin.id());
        assertThat(verifyMfa(first, bad, 0).status()).isEqualTo(401);
        assertThat(verifyMfa(first, bad, 1).status()).isEqualTo(401);
        String next = loginMfa(admin, 1);
        assertThat(verifyMfa(first, code(admin.secret()), 0).status()).isEqualTo(401);
        assertThat(verifyMfa(next, bad, 0).status()).isEqualTo(401);
        assertThat(verifyMfa(next, bad, 1).status()).isEqualTo(401);
        var exhausted = verifyMfa(next, bad, 0);
        assertThat(exhausted.status()).isEqualTo(429);
        assertThat(
                        Long.parseLong(
                                exhausted.raw().headers().firstValue("Retry-After").orElseThrow()))
                .isBetween(1L, 300L);
        assertThat(
                        post(
                                        GATEWAY.getLast(),
                                        "/api/v1/platform/auth/login",
                                        Map.of(
                                                "usernameOrEmail",
                                                admin.username(),
                                                "password",
                                                admin.password()),
                                        null)
                                .status())
                .isEqualTo(429);
        var after =
                fixture.root.queryForMap(
                        "select episode_id,expires_at,failures from "
                                + fixture.schema
                                + ".auth_mfa_episodes where user_id=?",
                        admin.id());
        assertThat(after.get("episode_id")).isEqualTo(before.get("episode_id"));
        assertThat(after.get("expires_at")).isEqualTo(before.get("expires_at"));
        assertThat(after.get("failures")).isEqualTo(5);
        assertThat(audits(admin)).isZero();
        fixture.root.update(
                "update "
                        + fixture.schema
                        + ".auth_mfa_episodes set created_at=clock_timestamp()-interval '10"
                        + " minutes',expires_at=clock_timestamp()-interval '5 minutes' where"
                        + " user_id=?",
                admin.id());
        String fresh = loginMfa(admin, 0);
        assertThat(
                        fixture.root.queryForObject(
                                "select failures from "
                                        + fixture.schema
                                        + ".auth_mfa_episodes where user_id=?",
                                Integer.class,
                                admin.id()))
                .isZero();
        assertThat(verifyMfa(fresh, code(admin.secret()), 1).status()).isEqualTo(200);
    }

    @Test
    void mfaConcurrentCompletionIssuesOneJwtAndAudit() throws Exception {
        Admin admin = admin(true);
        String proof = loginMfa(admin, 0), valid = code(admin.secret());
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first =
                    executor.submit(
                            () -> {
                                barrier.await();
                                return verifyMfa(proof, valid, 0).status();
                            });
            var next =
                    executor.submit(
                            () -> {
                                barrier.await();
                                return verifyMfa(proof, valid, 1).status();
                            });
            assertThat(List.of(first.get(25, TimeUnit.SECONDS), next.get(25, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 401);
        }
        assertThat(audits(admin)).isEqualTo(1);
        assertThat(
                        fixture.root.queryForObject(
                                "select count(*) from "
                                        + fixture.schema
                                        + ".auth_mfa_challenges where user_id=? and consumed_at is"
                                        + " not null",
                                Integer.class,
                                admin.id()))
                .isEqualTo(1);
    }

    @Test
    void mfaSecurityChangesAndLegacyFormatsNeverBecomeEnrollment() throws Exception {
        for (String change : List.of("password", "role", "status", "factor", "identifier")) {
            Admin admin = admin(true);
            String proof = loginMfa(admin, 0);
            switch (change) {
                case "identifier" ->
                        fixture.root.update(
                                "update "
                                        + fixture.schema
                                        + ".users set username=username||'-changed' where id=?",
                                admin.id());
                case "password" ->
                        fixture.root.update(
                                "update "
                                        + fixture.schema
                                        + ".users set password_hash=? where id=?",
                                new BCryptPasswordEncoder().encode(token()),
                                admin.id());
                case "role" -> {
                    fixture.root.update(
                            "update " + fixture.schema + ".users set role_code='OWNER' where id=?",
                            admin.id());
                    fixture.root.update(
                            "update "
                                    + fixture.schema
                                    + ".users set role_code='SUPER_ADMIN' where id=?",
                            admin.id());
                }
                case "status" -> {
                    fixture.root.update(
                            "update " + fixture.schema + ".users set status='LOCKED' where id=?",
                            admin.id());
                    fixture.root.update(
                            "update " + fixture.schema + ".users set status='ACTIVE' where id=?",
                            admin.id());
                }
                default ->
                        fixture.root.update(
                                "update "
                                        + fixture.schema
                                        + ".users set two_factor_secret=? where id=?",
                                TOTP.generateSecret(),
                                admin.id());
            }
            var denied = verifyMfa(proof, code(admin.secret()), 1);
            assertThat(denied.status()).isEqualTo(409);
            noJwt(denied);
            assertThat(audits(admin)).isZero();
        }
        Admin broken = admin(false);
        fixture.root.update(
                "update " + fixture.schema + ".users set two_factor_enabled=true where id=?",
                broken.id());
        assertThat(
                        post(
                                        GATEWAY.getFirst(),
                                        "/api/v1/platform/auth/login",
                                        Map.of(
                                                "usernameOrEmail",
                                                broken.username(),
                                                "password",
                                                broken.password()),
                                        null)
                                .status())
                .isEqualTo(409);
        for (String proof :
                List.of(UUID.randomUUID().toString(), token(), "ordinary-session", "123456")) {
            assertThat(verifyMfa(proof, "000000", 0).status()).isEqualTo(401);
        }
    }

    @Test
    void mfaAuditRollbackNeverReturnsJwtOrInstallsFactor() throws Exception {
        Admin admin = admin(false);
        authorizeBootstrap(admin);
        String proof = loginMfa(admin, 0), secret = setupMfa(proof, 0);
        fixture.root.execute(
                "create function "
                        + fixture.schema
                        + ".reject_qa_audit() returns trigger language plpgsql as $$ begin raise"
                        + " exception 'owned audit rejection'; end $$");
        fixture.root.execute(
                "create trigger reject_qa_audit before insert on "
                        + fixture.schema
                        + ".platform_audit_logs for each row execute function "
                        + fixture.schema
                        + ".reject_qa_audit()");
        try {
            var failed =
                    post(
                            GATEWAY.getLast(),
                            "/api/v1/platform/auth/2fa/enable",
                            Map.of("tempToken", proof, "code", code(secret)),
                            null);
            assertThat(failed.status()).isEqualTo(503);
            noJwt(failed);
        } finally {
            fixture.root.execute(
                    "drop trigger reject_qa_audit on " + fixture.schema + ".platform_audit_logs");
        }
        assertThat(
                        fixture.root.queryForObject(
                                "select two_factor_enabled from "
                                        + fixture.schema
                                        + ".users where id=?",
                                Boolean.class,
                                admin.id()))
                .isFalse();
        assertThat(
                        fixture.root.queryForObject(
                                "select count(*) from "
                                        + fixture.schema
                                        + ".auth_mfa_factors where user_id=?",
                                Integer.class,
                                admin.id()))
                .isZero();
        assertThat(
                        fixture.root.queryForObject(
                                "select consumed_at is null from "
                                        + fixture.schema
                                        + ".auth_mfa_challenges where user_id=? and consumed_at is"
                                        + " null",
                                Boolean.class,
                                admin.id()))
                .isTrue();
        assertThat(
                        post(
                                        GATEWAY.getFirst(),
                                        "/api/v1/platform/auth/2fa/enable",
                                        Map.of("tempToken", proof, "code", code(secret)),
                                        null)
                                .status())
                .isEqualTo(200);
    }

    @Test
    void mfaKeysRotationTamperAndMissingKeysFailWithoutDowngrade() throws Exception {
        Admin admin = admin(false);
        authorizeBootstrap(admin);
        String proof = loginMfa(admin, 0);
        try {
            Files.delete(mfaKeys);
            var missing =
                    post(
                            GATEWAY.getFirst(),
                            "/api/v1/platform/auth/2fa/setup",
                            Map.of("tempToken", proof),
                            null);
            assertThat(missing.status()).isEqualTo(503);
            noJwt(missing);
            Admin legacy = admin(true);
            assertThat(verifyMfa(loginMfa(legacy, 1), code(legacy.secret()), 0).status())
                    .isEqualTo(200);
            writeKeys("first", true);
            String secret = setupMfa(proof, 0);
            writeKeys("next", true);
            assertThat(
                            post(
                                            GATEWAY.getLast(),
                                            "/api/v1/platform/auth/2fa/enable",
                                            Map.of("tempToken", proof, "code", code(secret)),
                                            null)
                                    .status())
                    .isEqualTo(200);
            assertThat(
                            fixture.root.queryForObject(
                                    "select ciphertext from "
                                            + fixture.schema
                                            + ".auth_mfa_factors where user_id=?",
                                    String.class,
                                    admin.id()))
                    .startsWith("v1.next.");
            writeKeys("next", false);
            assertThat(verifyMfa(loginMfa(admin, 1), code(secret), 0).status()).isEqualTo(200);
            fixture.root.update(
                    "update "
                            + fixture.schema
                            + ".auth_mfa_factors set ciphertext=ciphertext||'corrupt' where"
                            + " user_id=?",
                    admin.id());
            var tampered = verifyMfa(loginMfa(admin, 0), code(secret), 1);
            assertThat(tampered.status()).isEqualTo(503);
            noJwt(tampered);
        } finally {
            writeKeys("first", true);
        }
    }

    @Test
    void mfaRevokedBootstrapAndCrossPurposeCredentialsCannotEnroll() throws Exception {
        Admin admin = admin(false);
        UUID grant = authorizeBootstrap(admin);
        String proof = loginMfa(admin, 0);
        fixture.root.update(
                "update "
                        + fixture.schema
                        + ".auth_mfa_bootstrap_authorizations set"
                        + " expires_at=clock_timestamp()-interval '1 minute' where id=?",
                grant);
        assertThat(
                        post(
                                        GATEWAY.getLast(),
                                        "/api/v1/platform/auth/2fa/setup",
                                        Map.of("tempToken", proof),
                                        null)
                                .status())
                .isEqualTo(403);
        assertThat(
                        fixture.root.queryForObject(
                                "select pending_factor is null from "
                                        + fixture.schema
                                        + ".auth_mfa_challenges where user_id=?",
                                Boolean.class,
                                admin.id()))
                .isTrue();
        var registration = account();
        assertThat(verifyMfa(registration.path("registrationProof").asText(), "000000", 0).status())
                .isEqualTo(401);
        Admin enabled = admin(true);
        String verify = loginMfa(enabled, 0);
        var create = store(registration, "cross-purpose");
        var substituted = new HashMap<>(create);
        substituted.put("userId", enabled.id().toString());
        assertThat(
                        post(
                                        GATEWAY.getLast(),
                                        "/api/v1/auth/registration/store",
                                        substituted,
                                        verify)
                                .status())
                .isEqualTo(401);
        String reset = token();
        CANARIES.add(reset);
        fixture.root.update(
                "insert into "
                        + fixture.schema
                        + ".password_reset_tokens(user_id,token_hash,expires_at,used) values"
                        + " (?,?,clock_timestamp()+interval '30 minutes',false)",
                enabled.id(),
                PasswordResetTokenServiceImpl.hashToken(reset));
        assertThat(verifyMfa(reset, "000000", 0).status()).isEqualTo(401);
    }

    @Test
    void mfaExpiryIsRecheckedAfterWaitingForTheAccountLock() throws Exception {
        Admin admin = admin(true);
        String proof = loginMfa(admin, 0);
        try (var lock = fixture.runtime.getDataSource().getConnection();
                var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            lock.setAutoCommit(false);
            try (var scope = lock.prepareStatement("select set_config('bf.auth_subject',?,true)")) {
                scope.setString(1, admin.id().toString());
                scope.execute();
            }
            try (var statement =
                    lock.prepareStatement("select id from users where id=? for update")) {
                statement.setObject(1, admin.id());
                statement.executeQuery().close();
            }
            var future = executor.submit(() -> verifyMfa(proof, code(admin.secret()), 1));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            boolean waiting = false;
            while (System.nanoTime() < deadline) {
                if (fixture.root.queryForObject(
                                "select count(*) from pg_stat_activity where usename=? and"
                                        + " wait_event_type='Lock'",
                                Integer.class,
                                fixture.role)
                        > 0) {
                    waiting = true;
                    break;
                }
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
            }
            assertThat(waiting).as("actual receiver waited on database lock").isTrue();
            fixture.root.update(
                    "update "
                            + fixture.schema
                            + ".auth_mfa_challenges set created_at=clock_timestamp()-interval '10"
                            + " minutes',expires_at=clock_timestamp()-interval '5 minutes' where"
                            + " user_id=?",
                    admin.id());
            lock.commit();
            var result = future.get(25, TimeUnit.SECONDS);
            assertThat(result.status()).isEqualTo(401);
            noJwt(result);
        }
        assertThat(audits(admin)).isZero();
    }

    static String docker(List<String> arguments) throws Exception {
        var command = new ArrayList<String>();
        command.add(System.getenv("AUTH_TEST_DOCKER_PATH"));
        command.add("--context");
        command.add(System.getenv("AUTH_TEST_DOCKER_CONTEXT"));
        command.addAll(arguments);
        Process process =
                new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
            throw new AssertionError("Owned fixture Docker action failed");
        }
        if (arguments.size() == 2
                && "start".equals(arguments.getFirst())
                && arguments.get(1).equals(System.getenv("AUTH_TEST_PG_CONTAINER_ID"))) {
            // A root SQL connection alone cannot prove that both application pools recovered.
            // Probe a public, read-only lookup of a deliberately absent synthetic tenant.
            // Never retry MFA consumption or change its exact 200/401 assertions.
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
            for (int auth : AUTH) {
                int consecutive = 0, unavailable = 0;
                while (consecutive < 2 && System.nanoTime() < until) {
                    try {
                        var request =
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        "http://127.0.0.1:"
                                                                + auth
                                                                + "/api/v1/auth/tenants/resolve"))
                                        .timeout(Duration.ofSeconds(1))
                                        .header("Content-Type", "application/json")
                                        .POST(
                                                HttpRequest.BodyPublishers.ofString(
                                                        "{\"tenantCode\":\"qa-recovery-"
                                                                + System.getenv("BF_QA_RUN_ID")
                                                                + "\"}"))
                                        .build();
                        int status =
                                HTTP.send(request, HttpResponse.BodyHandlers.discarding())
                                        .statusCode();
                        if (status == 404) {
                            consecutive++;
                        } else {
                            consecutive = 0;
                            unavailable++;
                        }
                    } catch (IOException transientUnavailable) {
                        consecutive = 0;
                        unavailable++;
                    }
                    if (consecutive < 2) {
                        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(30));
                    }
                }
                assertThat(consecutive)
                        .as("owned Auth PostgreSQL datasource recovered before consume assertions")
                        .isEqualTo(2);
                Files.writeString(
                        IdentityLifecycleProvidersPostgresTest.output.resolve(
                                "postgres-recovery-readiness.log"),
                        "port=" + auth + " unavailable=" + unavailable + " readOnlyReady=2\n",
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND);
            }
        }
        return output.trim();
    }

    static String ownedContainer(String kind) throws Exception {
        String id = System.getenv("AUTH_TEST_" + kind + "_CONTAINER_ID");
        assertThat(id).matches("[a-f0-9]{64}");
        var context =
                JSON.readTree(
                                docker(
                                        List.of(
                                                "context",
                                                "inspect",
                                                System.getenv("AUTH_TEST_DOCKER_CONTEXT"))))
                        .get(0);
        assertThat(context.path("Endpoints").path("docker").path("Host").asText())
                .isEqualTo(System.getenv("AUTH_TEST_DOCKER_ENDPOINT"));
        var info = JSON.readTree(docker(List.of("inspect", id))).get(0);
        assertThat(info.path("Id").asText()).isEqualTo(id);
        assertThat(info.path("Image").asText())
                .isEqualTo(System.getenv("AUTH_TEST_" + kind + "_IMAGE_ID"));
        assertThat(info.path("Config").path("Labels").path("bf.qa.run").asText())
                .isEqualTo(System.getenv("BF_QA_RUN_ID"));
        assertThat(info.path("Config").path("Labels").path("bf.qa.suite").asText())
                .isEqualTo("auth-identity");
        String name = kind.equals("PG") ? "/bf-auth-pg-" : "/bf-auth-redis-";
        assertThat(info.path("Name").asText()).isEqualTo(name + System.getenv("BF_QA_RUN_ID"));
        return id;
    }

    @Test
    void mfaDatabaseOutageFailsClosedAndRecoveryPreservesConsumeState() throws Exception {
        Admin admin = admin(true);
        String proof = loginMfa(admin, 0);
        String container = ownedContainer("PG");
        try {
            docker(List.of("stop", "--time", "2", container));
            var denied = verifyMfa(proof, code(admin.secret()), 1);
            assertThat(denied.status()).isEqualTo(503);
            noJwt(denied);
        } finally {
            docker(List.of("start", container));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
            boolean ready = false;
            while (System.nanoTime() < deadline) {
                try {
                    if (fixture.root.queryForObject("select 1", Integer.class) == 1) {
                        ready = true;
                        break;
                    }
                } catch (DataAccessException unavailable) {
                }
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(30));
            }
            assertThat(ready).as("owned PostgreSQL recovered").isTrue();
        }
        assertThat(audits(admin)).isZero();
        assertThat(
                        fixture.root.queryForObject(
                                "select consumed_at is null from "
                                        + fixture.schema
                                        + ".auth_mfa_challenges where user_id=?",
                                Boolean.class,
                                admin.id()))
                .isTrue();
        assertThat(verifyMfa(proof, code(admin.secret()), 0).status()).isEqualTo(200);
        assertThat(verifyMfa(proof, code(admin.secret()), 1).status()).isEqualTo(401);
    }

    @Test
    void mfaRedisOutageDoesNotResurrectExpiredOrConsumedProofs() throws Exception {
        Admin consumed = admin(true);
        String used = loginMfa(consumed, 0);
        assertThat(verifyMfa(used, code(consumed.secret()), 1).status()).isEqualTo(200);
        Admin expired = admin(true);
        String old = loginMfa(expired, 1);
        fixture.root.update(
                "update "
                        + fixture.schema
                        + ".auth_mfa_challenges set created_at=clock_timestamp()-interval '10"
                        + " minutes',expires_at=clock_timestamp()-interval '5 minutes' where"
                        + " user_id=?",
                expired.id());
        String container = ownedContainer("REDIS");
        try {
            docker(List.of("stop", "--time", "2", container));
            assertThat(verifyMfa(used, code(consumed.secret()), 0).status()).isEqualTo(401);
            assertThat(verifyMfa(old, code(expired.secret()), 1).status()).isEqualTo(401);
            assertThat(verifyMfa(UUID.randomUUID().toString(), "000000", 0).status())
                    .isEqualTo(401);
            Admin valid = admin(true);
            assertThat(verifyMfa(loginMfa(valid, 0), code(valid.secret()), 1).status())
                    .isEqualTo(200);
        } finally {
            docker(List.of("start", container));
        }
        assertThat(verifyMfa(used, code(consumed.secret()), 1).status()).isEqualTo(401);
    }
}
