package com.bf.catalog.evidence;

import static com.bf.catalog.evidence.EvidenceJson.canonical;
import static com.bf.catalog.evidence.EvidenceJson.object;
import static com.bf.catalog.evidence.EvidenceJson.stored;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.catalog.CatalogServiceApplication;
import com.bf.catalog.service.SalesQuoteSelectionService;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import org.flywaydb.core.Flyway;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import com.bf.catalog.scheduler.BranchProductAvailabilityScheduler;
import com.bf.catalog.service.MenuOptionsService;
import com.bf.catalog.service.MenuOptionsService.Assignment;
import com.bf.catalog.service.MenuOptionsService.Definition;
import com.bf.catalog.service.MenuOptionsService.Item;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.exception.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Real PostgreSQL + real TCP, never a business database. Non-owner login for every runtime
 * assertion.
 */
@EnabledIfEnvironmentVariable(
        named = "CATALOG_TEST_JDBC_URL",
        matches = ".*[/]catalog_evidence_test([?].*)?")
class EvidencePostgresTest {
    static HikariDataSource admin;
    static ConfigurableApplicationContext app;
    static JdbcTemplate db, root;
    static TransactionTemplate tx;
    static String schema, role, secret, readSecret, disabledSecret, rotatedSecret, gatewaySecret;
    static String quoteSecret;
    static int port;
    static final UUID TENANT = UUID.randomUUID(),
            BRANCH = UUID.randomUUID(),
            OTHER_BRANCH = UUID.randomUUID();
    static final UUID RECIPE_PRINCIPAL = UUID.randomUUID();
    static final EvidenceSettings.Scope SCOPE = new EvidenceSettings.Scope(TENANT, BRANCH);
    static HttpClient http;
    EvidenceService service;
    UUID variant, product, group, option, category;

    @BeforeAll
    static void start() {
        var c = new HikariConfig();
        c.setJdbcUrl(System.getenv("CATALOG_TEST_JDBC_URL"));
        c.setUsername(System.getenv("CATALOG_TEST_DB_USER"));
        c.setPassword(System.getenv("CATALOG_TEST_DB_PASSWORD"));
        admin = new HikariDataSource(c);
        root = new JdbcTemplate(admin);
        String suffix = UUID.randomUUID().toString().replace("-", "");
        schema = "cat_test_" + suffix;
        role = "cat_role_" + suffix;
        // Explicit upgrade from V3, preserving a real legacy row before V4.
        Flyway.configure()
                .dataSource(admin)
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/migration")
                .target("3")
                .load()
                .migrate();
        root.update(
                "insert into "
                        + schema
                        + ".categories(id,tenant_id,category_code,category_name) values(?,?,?,?)",
                UUID.randomUUID(),
                TENANT,
                "UPGRADE",
                "Upgrade survivor");
        Flyway.configure()
                .dataSource(admin)
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/migration")
                .load()
                .migrate();
        String password = UUID.randomUUID().toString();
        secret = UUID.randomUUID().toString();
        readSecret = UUID.randomUUID().toString();
        disabledSecret = UUID.randomUUID().toString();
        rotatedSecret = UUID.randomUUID().toString();
        gatewaySecret = UUID.randomUUID().toString();
        root.execute(
                "create role "
                        + role
                        + " login nosuperuser nobypassrls nocreatedb nocreaterole noinherit"
                        + " password '"
                        + password
                        + "'");
        root.execute("grant usage on schema " + schema + " to " + role);
        root.execute("grant execute on function " + schema + ".catalog_owner_graph_valid(uuid), "
                + schema + ".catalog_due_tenants(), " + schema + ".catalog_quote_setting(uuid,uuid,uuid) to " + role);
        root.execute("grant select on all tables in schema " + schema + " to " + role);
        root.execute(
                "grant insert on "
                        + schema
                        + ".catalog_evidence_requests,"
                        + schema
                        + ".catalog_owner_evidence,"
                        + schema
                        + ".catalog_evidence_claims,"
                        + schema
                        + ".catalog_evidence_audit to "
                        + role);
        root.execute("grant update on " + schema + ".catalog_evidence_requests to " + role);
        root.execute("grant insert, update on " + schema + ".product_branch_settings to " + role);
        root.execute("grant insert on " + schema + ".price_activity to " + role);
        root.execute("grant insert on " + schema + ".product_availability_logs to " + role);
        var args =
                new ArrayList<>(
                        List.of(
                                "--server.port=0",
                                "--spring.datasource.url="
                                        + System.getenv("CATALOG_TEST_JDBC_URL")
                                        + "?currentSchema="
                                        + schema,
                                "--spring.datasource.username=" + role,
                                "--spring.datasource.password=" + password,
                                "--spring.datasource.driver-class-name=org.postgresql.Driver",
                                "--spring.jpa.hibernate.ddl-auto=none",
                                "--spring.jpa.show-sql=false",
                                "--spring.jpa.open-in-view=false",
                                "--spring.jpa.properties.hibernate.session_factory.statement_inspector="
                                        + OwnerQuerySqlInspector.class.getName(),
                                "--spring.flyway.enabled=false",
                                "--catalog.availability.auto-resume-cron=-",
                                "--security.internal.secret-key=" + gatewaySecret,
                                "--catalog.evidence.storage-attempts=4"));
        quoteSecret = UUID.randomUUID().toString();
        args.add("--catalog.order-secret=" + quoteSecret);
        grant(
                args,
                0,
                secret,
                "RECIPE_CATALOG_CAPTURE,RECIPE_CATALOG_CLAIM,RECIPE_CATALOG_READ",
                true);
        grant(args, 1, readSecret, "RECIPE_CATALOG_READ", true);
        grant(args, 2, disabledSecret, "RECIPE_CATALOG_READ", false);
        grant(
                args,
                3,
                rotatedSecret,
                "RECIPE_CATALOG_CAPTURE,RECIPE_CATALOG_CLAIM,RECIPE_CATALOG_READ",
                true);
        args.addAll(
                List.of(
                        "--catalog.evidence.admissions[0].tenant-id=" + TENANT,
                        "--catalog.evidence.admissions[0].branch-id=" + BRANCH,
                        "--catalog.evidence.admissions[0].revision=1",
                        "--catalog.evidence.admissions[0].approval-reference=QA-only-explicit-fixture",
                        "--catalog.evidence.admissions[0].effective-from=2020-01-01T00:00:00Z",
                        "--catalog.evidence.admissions[0].admission-window=PT30M",
                        "--catalog.evidence.admissions[0].approved=true"));
        app =
                new SpringApplicationBuilder(CatalogServiceApplication.class)
                        .run(args.toArray(String[]::new));
        port = ((WebServerApplicationContext) app).getWebServer().getPort();
        db = app.getBean(JdbcTemplate.class);
        tx =
                new TransactionTemplate(
                        new DataSourceTransactionManager(
                                Objects.requireNonNull(db.getDataSource())));
        http = HttpClient.newHttpClient();
    }

    static void grant(List<String> args, int i, String secret, String actions, boolean enabled) {
        String p = "--catalog.evidence.grants[" + i + "].";
        args.addAll(
                List.of(
                        p + "credential-id=qa-" + i,
                        p + "principal-id=" + (i == 1 ? UUID.randomUUID() : RECIPE_PRINCIPAL),
                        p + "secret=" + secret,
                        p + "actions=" + actions,
                        p + "revision=1",
                        p + "enabled=" + enabled,
                        p + "allowed-scopes[0].tenant-id=" + TENANT,
                        p + "allowed-scopes[0].branch-id=" + BRANCH,
                        p + "allowed-scopes[1].tenant-id=" + TENANT,
                        p + "allowed-scopes[1].branch-id=" + OTHER_BRANCH));
    }

    @AfterAll
    static void stop() {
        if (http != null) {
            http.close();
        }
        if (app != null) {
            app.close();
        }
        if (root != null) {
            if (schema != null) {
                root.execute("drop schema if exists " + schema + " cascade");
            }
            if (role != null) {
                root.execute("drop role if exists " + role);
            }
        }
        if (admin != null) {
            admin.close();
        }
    }

    EvidenceSettings settings(Duration window) {
        return new EvidenceSettings(
                null,
                List.of(
                        new EvidenceSettings.Admission(
                                TENANT,
                                BRANCH,
                                "1",
                                "QA-explicit-only",
                                Instant.EPOCH,
                                window,
                                true)),
                4);
    }

    EvidenceService fixtureService(EvidenceSettings settings) {
        return fixtureService(settings, new EvidenceGraphReader(db));
    }

    EvidenceService fixtureService(EvidenceSettings settings, EvidenceGraphReader graph) {
        return new EvidenceService(
                new EvidenceRepository(db, graph),
                new EvidenceTransactions(db, settings),
                settings);
    }

    @BeforeEach
    void fixture() {
        service = app.getBean(EvidenceService.class);
        product = UUID.randomUUID();
        variant = UUID.randomUUID();
        group = UUID.randomUUID();
        option = UUID.randomUUID();
        category = UUID.randomUUID();
        root.update(
                "insert into "
                        + schema
                        + ".categories(id,tenant_id,category_code,category_name) values(?,?,?,?)",
                category,
                TENANT,
                category.toString().substring(0, 20),
                "QA");
        root.update(
                "insert into "
                        + schema
                        + ".products(id,tenant_id,category_id,product_code,product_name,price,unit)"
                        + " values(?,?,?,?,?,10,'cup')",
                product,
                TENANT,
                category,
                product.toString(),
                "QA");
        root.update(
                "update " + schema + ".products set prep_area_id=? where id=?",
                UUID.randomUUID(),
                product); // Explicit QA legacy hint; never authoritative Kitchen route.
        root.update(
                "insert into "
                        + schema
                        + ".product_variants(id,tenant_id,product_id,size_code,size_name,base_price)"
                        + " values(?,?,?,'M','M',10)",
                variant,
                TENANT,
                product);
        root.update(
                "insert into "
                        + schema
                        + ".option_groups(id,tenant_id,group_code,group_name,selection_type)"
                        + " values(?,?,?,?,'SINGLE')",
                group,
                TENANT,
                group.toString().substring(0, 20),
                "QA");
        root.update(
                "insert into "
                        + schema
                        + ".product_option_groups(id,tenant_id,product_id,option_group_id)"
                        + " values(?,?,?,?)",
                UUID.randomUUID(),
                TENANT,
                product,
                group);
        root.update(
                "insert into "
                        + schema
                        + ".option_items(id,tenant_id,option_group_id,item_code,item_name,is_topping)"
                        + " values(?,?,?,?,?,true)",
                option,
                TENANT,
                group,
                option.toString().substring(0, 20),
                "QA");
    }

    ObjectNode capture() {
        var n =
                object().put("schemaVersion", 1)
                        .put("requestId", UUID.randomUUID().toString())
                        .put("bindingRequestId", UUID.randomUUID().toString())
                        .put("orderId", UUID.randomUUID().toString())
                        .put("sendPartId", UUID.randomUUID().toString())
                        .put("variantId", variant.toString())
                        .put("quantity", 1);
        n.putArray("selectedOptionItemIds").add(option.toString());
        return n;
    }

    ObjectNode claim(ObjectNode request, EvidenceService.Receipt receipt) {
        return object().put("schemaVersion", 1)
                .put("claimRequestId", UUID.randomUUID().toString())
                .put("bindingRequestId", request.path("bindingRequestId").asText())
                .put("orderId", request.path("orderId").asText())
                .put("sendPartId", request.path("sendPartId").asText())
                .put("evidenceDigest", receipt.data().get("digest").toString())
                .put("bindingContentDigest", "a".repeat(64));
    }

    UUID evidence(EvidenceService.Receipt r) {
        return UUID.fromString(r.data().get("evidenceId").toString());
    }

    void fails(String code, Runnable action) {
        assertThatThrownBy(() -> action.run())
                .isInstanceOfSatisfying(
                        EvidenceFailure.class, e -> assertThat(e.code).isEqualTo(code));
    }

    HttpResponse<String> call(
            String method, String path, String token, UUID branch, String body, String... headers)
            throws Exception {
        return callAs(TENANT, method, path, token, branch, body, headers);
    }

    private HttpResponse<String> callAs(
            UUID tenant, String method, String path, String token, UUID branch, String body, String... headers)
            throws Exception {
        var b =
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .header("X-Tenant-Id", tenant.toString())
                        .header("X-Branch-Id", branch.toString());
        if (token != null) {
            b.header("X-Internal-Secret", token);
        }
        if (headers.length > 0) {
            b.headers(headers);
        }
        b.method(
                method,
                body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void manageMenuOptions() throws Exception {
        var options = app.getBean(MenuOptionsService.class);
        var path = "/api/v1/products/option-groups";
        var actor = UUID.randomUUID().toString();
        for (String role : List.of("OWNER", "MANAGER", "CASHIER")) {
            var response = call("GET", path, gatewaySecret, BRANCH, null,
                    "X-User-Role", role, "X-User-Id", actor);
            assertThat(response.statusCode()).as(role).isEqualTo(role.equals("CASHIER") ? 403 : 200);
        }
        // Grant only the menu writer privileges for this case, keeping the evidence fixture restricted.
        String groups = schema + ".option_groups, " + schema + ".option_items";
        root.execute("grant insert, update on " + groups + " to " + role);
        root.execute("grant insert, delete on " + schema + ".product_option_groups to " + role);
        root.execute("grant update (product_name) on " + schema + ".products to " + role);
        try {
            TenantContextHolder.setTenantId(TENANT);
            var original = options.list().stream().filter(g -> g.products().contains(product))
                    .map(MenuOptionsService.Group::id).toList();
            var first = new Item(null, "Cream", 5000L, true);
            UUID id = options.save(null, new Definition("Extra", 0, 1, List.of(first)));
            var saved = options.list().stream().filter(g -> g.id().equals(id)).findFirst().orElseThrow();
            var item = saved.items().get(0).id();
            options.save(id, new Definition("Extra", 1, 1, List.of(new Item(item, "Cream", 7000L, true))));
            options.assign(product, new Assignment(original, List.of(id)));
            var updated = options.list().stream().filter(g -> g.id().equals(id)).findFirst().orElseThrow();
            assertThat(updated.products()).containsExactly(product);
            assertThat(updated.items().get(0).id()).isEqualTo(item);
            assertThat(updated.items().get(0).price()).isEqualTo(7000L);
            assertThatThrownBy(() -> options.assign(product, new Assignment(List.of(id), List.of(UUID.randomUUID()))))
                    .isInstanceOf(RuntimeException.class);
            TenantContextHolder.setTenantId(UUID.randomUUID());
            assertThat(options.list()).isEmpty();
            assertThatThrownBy(() -> options.assign(product, new Assignment(List.of(id), List.of())))
                    .isInstanceOf(RuntimeException.class);
            TenantContextHolder.setTenantId(TENANT);
            options.assign(product, new Assignment(List.of(id), original));
        } finally {
            TenantContextHolder.clear();
            root.execute("revoke insert, update on " + groups + " from " + role);
            root.execute("revoke insert, delete on " + schema + ".product_option_groups from " + role);
            root.execute("revoke update (product_name) on " + schema + ".products from " + role);
        }
    }

    @Test
    void foreignCatalogIdsAreInvisibleAndCannotBeMutated() throws Exception {
        UUID other = UUID.randomUUID();
        var owner = new String[] {"X-User-Role", "OWNER", "X-User-Id", UUID.randomUUID().toString(),
                "Content-Type", "application/json"};
        String item = "/api/v1/products/" + product;
        String groupPath = "/api/v1/categories/" + category;
        var before = ownerQueryDatabaseSnapshot();
        for (String path : List.of(item, groupPath)) {
            assertThat(call("GET", path, gatewaySecret, BRANCH, null, owner).statusCode()).as(path).isEqualTo(200);
            var payload = path.equals(item)
                    ? "{\"productName\":\"Changed\",\"unit\":\"cup\",\"price\":9}"
                    : "{\"categoryName\":\"Changed\"}";
            for (String method : List.of("GET", "PUT", "DELETE")) {
                var response = callAs(other, method, path, gatewaySecret, BRANCH, method.equals("PUT") ? payload : null, owner);
                assertThat(response.statusCode()).as("%s %s", method, path).isIn(403, 404);
                assertThat(response.body()).doesNotContain(TENANT.toString(), product.toString(), category.toString());
            }
        }
        for (var attempt : List.of(
                new String[] {"PATCH", "/status", "{\"status\":\"OUT_OF_STOCK\"}"},
                new String[] {"GET", "/pos-options", null},
                new String[] {"PUT", "/branch-menu", "{\"priceOverride\":55000}"},
                new String[] {"DELETE", "/branch-menu", null})) {
            var response = callAs(other, attempt[0], item + attempt[1], gatewaySecret, BRANCH, attempt[2], owner);
            assertThat(response.statusCode()).as("%s %s", attempt[0], attempt[1]).isIn(403, 404);
        }
        for (String path : List.of("/api/v1/products", "/api/v1/categories", "/api/v1/products/branch-menu")) {
            var response = callAs(other, "GET", path, gatewaySecret, BRANCH, null, owner);
            assertThat(response.statusCode()).as(path).isEqualTo(200);
            assertThat(response.body()).doesNotContain(TENANT.toString(), product.toString(), category.toString());
        }
        String create = "{\"categoryId\":\"" + category + "\",\"productCode\":\"US19-QA\","
                + "\"productName\":\"Other Tea\",\"unit\":\"cup\",\"price\":9}";
        assertThat(callAs(other, "POST", "/api/v1/products", gatewaySecret, BRANCH, create, owner).statusCode())
                .isEqualTo(404);
        assertThat(ownerQueryDatabaseSnapshot()).isEqualTo(before);
        String label = "Other-" + other;
        root.execute("grant insert on " + schema + ".categories to " + role);
        try {
            var added = callAs(other, "POST", "/api/v1/categories", gatewaySecret, BRANCH,
                    "{\"categoryCode\":\"US19-QA\",\"categoryName\":\"" + label + "\"}", owner);
            assertThat(added.statusCode()).isEqualTo(201);
            assertThat(added.body()).contains(label);
        } finally {
            root.execute("revoke insert on " + schema + ".categories from " + role);
        }
        var own = call("GET", "/api/v1/categories", gatewaySecret, BRANCH, null, owner);
        assertThat(own.statusCode()).isEqualTo(200);
        assertThat(own.body()).doesNotContain(label);

    }

    @Test
    void upgradeAndRuntimeRoleHaveNoSeedAndNoOwnerBypass() {
        assertThat(
                        root.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".categories where category_code='UPGRADE'",
                                Integer.class))
                .isEqualTo(1);
        assertThat(
                        db.queryForObject(
                                "select rolsuper or rolbypassrls from pg_roles where"
                                        + " rolname=current_user",
                                Boolean.class))
                .isFalse();
        assertThat(db.queryForObject("select current_user::text", String.class)).isEqualTo(role);
        assertThat(
                        root.queryForObject(
                                "select count(*) from pg_class c join pg_namespace n on"
                                    + " n.oid=c.relnamespace where n.nspname=? and c.relname like"
                                    + " 'catalog_%' and c.relforcerowsecurity",
                                Integer.class, schema))
                .isEqualTo(4);
    }

    @Test
    void lostCaptureResponseReplaysWithoutLiveGraphOrConfig() {
        var input = capture();
        var first = service.capture(SCOPE, input);
        root.update("update " + schema + ".products set status='INACTIVE' where id=?", product);
        var replay = fixtureService(new EvidenceSettings(null, null, null)).capture(SCOPE, input);
        assertThat(replay.data()).isEqualTo(first.data());
        assertThat(replay.created()).isFalse();
        assertThat(service.get(SCOPE, evidence(first)).data()).isEqualTo(first.data());
        fails("OWNER_NOT_ELIGIBLE", () -> service.capture(SCOPE, capture()));
    }

    @Test
    void rrSnapshotIsCoherentDuringCommittedGraphMutation() {
        var writerTx = new TransactionTemplate(new DataSourceTransactionManager(admin));
        var reader =
                new EvidenceGraphReader(db) {
                    @Override
                    protected void afterVariantRead() {
                        writerTx.execute(
                                s -> {
                                    root.update(
                                            "update "
                                                    + schema
                                                    + ".products set status='INACTIVE' where id=?",
                                            product);
                                    root.update(
                                            "update "
                                                    + schema
                                                    + ".option_items set is_active=false where"
                                                    + " id=?",
                                            option);
                                    return null;
                                });
                    }
                };
        var receipt =
                fixtureService(settings(Duration.ofMinutes(1)), reader).capture(SCOPE, capture());
        var payload = stored(receipt.data().get("canonicalJson").toString());
        assertThat(payload.at("/ownerGraph/productStatus").asText()).isEqualTo("ACTIVE");
        assertThat(payload.at("/ownerGraph/groups/0/options/0/active").asBoolean()).isTrue();
        fails("OWNER_NOT_ELIGIBLE", () -> service.capture(SCOPE, capture()));
    }

    @Test
    void hiddenSelectedAndRequiredSelectionsRejectDurably() {
        root.update("update " + schema + ".option_items set is_active=false where id=?", option);
        var input = capture();
        fails("OPTION_SELECTION_INVALID", () -> service.capture(SCOPE, input));
        root.update("update " + schema + ".option_items set is_active=true where id=?", option);
        fails(
                "OPTION_SELECTION_INVALID",
                () -> service.capture(SCOPE, input)); // sticky business outcome, no recapture
        assertThat(
                        root.queryForObject(
                                "select state from "
                                        + schema
                                        + ".catalog_evidence_requests where request_id=?",
                                String.class,
                                UUID.fromString(input.path("requestId").asText())))
                .isEqualTo("REJECTED");
        root.update("update " + schema + ".option_groups set is_required=true where id=?", group);
        var empty = capture();
        empty.putArray("selectedOptionItemIds");
        fails("OPTION_SELECTION_INVALID", () -> service.capture(SCOPE, empty));
    }

    @Test
    void stoppedProductOutOfStockIsNotEligible() {
        root.update("update " + schema + ".products set status='OUT_OF_STOCK' where id=?", product);
        fails("OWNER_NOT_ELIGIBLE", () -> service.capture(SCOPE, capture()));
    }

    @Test
    void hiddenUnselectedOptionIsPreservedButNeverSelected() {
        UUID hidden = UUID.randomUUID();
        root.update(
                "insert into "
                        + schema
                        + ".option_items(id,tenant_id,option_group_id,item_code,item_name,is_active)"
                        + " values(?,?,?,?,?,false)",
                hidden,
                TENANT,
                group,
                hidden.toString().substring(0, 20),
                "hidden");
        var p = stored(service.capture(SCOPE, capture()).data().get("canonicalJson").toString());
        assertThat(p.at("/ownerGraph/groups/0/options").size()).isEqualTo(2);
    }

    @Test
    void captureConflictsChangedContentAndNormalizesSelectionOrder() {
        UUID second = UUID.randomUUID();
        root.update(
                "update "
                        + schema
                        + ".option_groups set selection_type='MULTI',max_select=2 where id=?",
                group);
        root.update(
                "insert into "
                        + schema
                        + ".option_items(id,tenant_id,option_group_id,item_code,item_name)"
                        + " values(?,?,?,?,?)",
                second,
                TENANT,
                group,
                second.toString().substring(0, 20),
                "second");
        var a = capture();
        a.withArray("selectedOptionItemIds").add(second.toString());
        var first = service.capture(SCOPE, a);
        var b = a.deepCopy();
        b.putArray("selectedOptionItemIds").add(second.toString()).add(option.toString());
        assertThat(service.capture(SCOPE, b).data()).isEqualTo(first.data());
        b.put("quantity", 2);
        fails("REQUEST_HASH_CONFLICT", () -> service.capture(SCOPE, b));
    }

    @Test
    void missingAdmissionConfigFailsClosedAndCanRecoverSamePendingIdentity() {
        var input = capture();
        var disabled = fixtureService(new EvidenceSettings(null, null, null));
        fails("EVIDENCE_ADMISSION_UNCONFIGURED", () -> disabled.capture(SCOPE, input));
        assertThat(service.capture(SCOPE, input).created()).isTrue();
    }

    @Test
    void expiredUnclaimedCannotBeClaimedButHistoryRemainsReadable() {
        var input = capture();
        var shortWindow = fixtureService(settings(Duration.ofNanos(1000)));
        var r = shortWindow.capture(SCOPE, input);
        fails(
                "EVIDENCE_ADMISSION_EXPIRED",
                () -> service.claim(SCOPE, evidence(r), claim(input, r), r.etag()));
        assertThat(service.get(SCOPE, evidence(r)).data()).isEqualTo(r.data());
    }

    @Test
    void lostClaimResponseRetriesAfterExpiryAndDoesNotRenewOrRelease() {
        var input = capture();
        var shortWindow = fixtureService(settings(Duration.ofSeconds(2)));
        var r = shortWindow.capture(SCOPE, input);
        var c = claim(input, r);
        var first = service.claim(SCOPE, evidence(r), c, r.etag());
        root.queryForObject(
                "select pg_sleep(greatest(0,extract(epoch from"
                        + " (?::timestamptz-clock_timestamp())))+0.01)",
                Object.class,
                r.data().get("expiresAt"));
        var replay = service.claim(SCOPE, evidence(r), c, r.etag());
        assertThat(replay.created()).isFalse();
        assertThat(replay.data()).isEqualTo(first.data());
        assertThat(
                        service.getClaim(
                                        SCOPE,
                                        evidence(r),
                                        UUID.fromString(c.path("claimRequestId").asText()))
                                .data())
                .isEqualTo(first.data());
        c.put("bindingContentDigest", "b".repeat(64));
        fails("REQUEST_HASH_CONFLICT", () -> service.claim(SCOPE, evidence(r), c, r.etag()));
    }

    @Test
    void claimRequiresPurposeAndEtagAndDoesNotRevalidateHiddenGraph() {
        var input = capture();
        var r = service.capture(SCOPE, input);
        var c = claim(input, r);
        fails("IF_MATCH_REQUIRED", () -> service.claim(SCOPE, evidence(r), c, null));
        fails(
                "EVIDENCE_ETAG_MISMATCH",
                () -> service.claim(SCOPE, evidence(r), c, "\"ce1:" + "b".repeat(64) + "\""));
        var bad = c.deepCopy().put("orderId", UUID.randomUUID().toString());
        fails("BINDING_CONTENT_CONFLICT", () -> service.claim(SCOPE, evidence(r), bad, r.etag()));
        root.update("update " + schema + ".option_items set is_active=false where id=?", option);
        assertThat(service.claim(SCOPE, evidence(r), c, r.etag()).created()).isTrue();
    }

    @Test
    void competingClaimsForOnePartHaveOneWinner() throws Exception {
        var a = capture();
        var b =
                a.deepCopy()
                        .put("requestId", UUID.randomUUID().toString())
                        .put("bindingRequestId", UUID.randomUUID().toString());
        var ra = service.capture(SCOPE, a);
        var rb = service.capture(SCOPE, b);
        var latch = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<String> ca =
                    () -> {
                        latch.await();
                        try {
                            service.claim(SCOPE, evidence(ra), claim(a, ra), ra.etag());
                            return "OK";
                        } catch (EvidenceFailure e) {
                            return e.code;
                        }
                    };
            Callable<String> cb =
                    () -> {
                        latch.await();
                        try {
                            service.claim(SCOPE, evidence(rb), claim(b, rb), rb.etag());
                            return "OK";
                        } catch (EvidenceFailure e) {
                            return e.code;
                        }
                    };
            var result = pool.invokeAll(List.of(ca, cb));
            assertThat(List.of(result.get(0).get(), result.get(1).get()))
                    .containsExactlyInAnyOrder("OK", "PURPOSE_ALREADY_CLAIMED");
        }
    }

    @Test
    void concurrentCaptureSameRequestPersistsOneEvidence() throws Exception {
        var input = capture();
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<EvidenceService.Receipt> task =
                    () -> {
                        barrier.await();
                        return service.capture(SCOPE, input);
                    };
            var results = pool.invokeAll(List.of(task, task));
            assertThat(results.get(0).get().data()).isEqualTo(results.get(1).get().data());
            assertThat(List.of(results.get(0).get().created(), results.get(1).get().created()))
                    .containsExactlyInAnyOrder(true, false);
        }
    }

    @Test
    void scheduledResumeKeepsFutureSettingAndWritesOneScopedLog() {
        UUID later = UUID.randomUUID();
        String settings = schema + ".product_branch_settings";
        root.update("insert into " + settings
                        + "(tenant_id,branch_id,product_id,is_available,available_again_at)"
                        + " values(?,?,?,false,now()-interval '1 hour'),(?,?,?,false,now()+interval '1 day')",
                TENANT, BRANCH, product, TENANT, later, product);
        var scheduler = app.getBean(BranchProductAvailabilityScheduler.class);
        assertThat(db.queryForList("select * from catalog_due_tenants()", UUID.class)).contains(TENANT);
        assertThat(db.queryForObject("select count(*) from product_branch_settings", Integer.class)).isZero();
        scheduler.scanAndAutoResumeExpiredDishes();
        assertThat(TenantContextHolder.getTenantId()).isNull();
        scheduler.scanAndAutoResumeExpiredDishes();
        assertThat(db.queryForList("select * from catalog_due_tenants()", UUID.class)).doesNotContain(TENANT);
        assertThat(root.queryForObject("select is_available from " + settings
                + " where tenant_id=? and branch_id=? and product_id=?", Boolean.class, TENANT, BRANCH, product)).isTrue();
        assertThat(root.queryForObject("select is_available from " + settings
                + " where tenant_id=? and branch_id=? and product_id=?", Boolean.class, TENANT, later, product)).isFalse();
        assertThat(root.queryForObject("select count(*) from " + schema
                + ".product_availability_logs where tenant_id=? and branch_id=? and product_id=?"
                + " and action='RESUME_AUTO_SCHEDULE'", Integer.class, TENANT, BRANCH, product)).isEqualTo(1);
    }

    @Test
    void forgedTenantLinksRejectWholeGraph() {
        root.update(
                "update " + schema + ".option_items set tenant_id=? where id=?",
                UUID.randomUUID(),
                option);
        fails("OWNER_GRAPH_INCOMPLETE", () -> service.capture(SCOPE, capture()));
    }

    @Test
    void directNonOwnerRlsAndImmutableHistoryAreEnforced() {
        var r = service.capture(SCOPE, capture());
        assertThat(db.queryForObject("select count(*) from catalog_owner_evidence", Integer.class))
                .isZero();
        assertThatThrownBy(
                        () ->
                                db.update(
                                        "insert into"
                                            + " catalog_evidence_requests(tenant_id,branch_id,request_id,request_hash,canonical_request)"
                                            + " values(?,?,?,?,'{}')",
                                        TENANT,
                                        BRANCH,
                                        UUID.randomUUID(),
                                        "a".repeat(64)))
                .isInstanceOf(DataAccessException.class);
        tx.execute(
                s -> {
                    db.queryForObject(
                            "select set_config('bf.evidence_tenant',?,true)",
                            String.class,
                            TENANT.toString());
                    db.queryForObject(
                            "select set_config('bf.evidence_branch',?,true)",
                            String.class,
                            OTHER_BRANCH.toString());
                    assertThat(
                                    db.queryForObject(
                                            "select count(*) from catalog_owner_evidence",
                                            Integer.class))
                            .isZero();
                    return null;
                });
        fails(
                "EVIDENCE_NOT_FOUND",
                () -> service.get(new EvidenceSettings.Scope(TENANT, OTHER_BRANCH), evidence(r)));
        assertThatThrownBy(
                        () ->
                                root.update(
                                        "update "
                                                + schema
                                                + ".catalog_owner_evidence set canonical_json='{}'"
                                                + " where evidence_id=?",
                                        evidence(r)))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> root.execute("truncate " + schema + ".catalog_evidence_claims"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(
                        () ->
                                root.update(
                                        "delete from "
                                                + schema
                                                + ".catalog_owner_evidence where evidence_id=?",
                                        evidence(r)))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void tcpCaptureReadClaimRecoveryAndConditionalGet() throws Exception {
        var input = capture();
        var response = call("POST", EvidenceSecurity.ROOT, secret, BRANCH, input.toString());
        assertThat(response.statusCode()).isEqualTo(201);
        var data = (ObjectNode) stored(response.body()).path("data");
        String id = data.path("evidenceId").asText(),
                etag = response.headers().firstValue("etag").orElseThrow();
        assertThat(
                        call(
                                        "GET",
                                        EvidenceSecurity.ROOT + "/" + id,
                                        secret,
                                        BRANCH,
                                        null,
                                        "If-None-Match",
                                        etag)
                                .statusCode())
                .isEqualTo(304);
        assertThat(
                        call(
                                        "GET",
                                        EvidenceSecurity.ROOT + "/" + id,
                                        secret,
                                        OTHER_BRANCH,
                                        null,
                                        "If-None-Match",
                                        etag)
                                .statusCode())
                .isEqualTo(404);
        var c = claim(input, service.get(SCOPE, UUID.fromString(id)));
        String path = EvidenceSecurity.ROOT + "/" + id + "/binding-claims";
        assertThat(call("POST", path, secret, BRANCH, c.toString()).statusCode()).isEqualTo(428);
        assertThat(call("POST", path, secret, BRANCH, c.toString(), "If-Match", etag).statusCode())
                .isEqualTo(201);
        assertThat(call("POST", path, secret, BRANCH, c.toString(), "If-Match", etag).statusCode())
                .isEqualTo(200);
        assertThat(
                        call(
                                        "GET",
                                        path + "/" + c.path("claimRequestId").asText(),
                                        readSecret,
                                        BRANCH,
                                        null)
                                .statusCode())
                .isEqualTo(200);
    }

    @Test
    void tcpRejectsSpoofedRolesWrongActionRevokedCredentialAndScope() throws Exception {
        String body = capture().toString();
        assertThat(
                        call(
                                        "POST",
                                        EvidenceSecurity.ROOT,
                                        null,
                                        BRANCH,
                                        body,
                                        "X-User-Role",
                                        "OWNER")
                                .statusCode())
                .isEqualTo(401);
        assertThat(call("POST", EvidenceSecurity.ROOT, disabledSecret, BRANCH, body).statusCode())
                .isEqualTo(401);
        assertThat(call("POST", EvidenceSecurity.ROOT, readSecret, BRANCH, body).statusCode())
                .isEqualTo(403);
        assertThat(
                        call("POST", EvidenceSecurity.ROOT, secret, UUID.randomUUID(), body)
                                .statusCode())
                .isEqualTo(403);
        assertThat(
                        call(
                                        "POST",
                                        EvidenceSecurity.ROOT,
                                        UUID.randomUUID().toString(),
                                        BRANCH,
                                        body,
                                        "X-User-Id",
                                        UUID.randomUUID().toString(),
                                        "X-User-Role",
                                        "OWNER")
                                .statusCode())
                .isEqualTo(401);
        assertThat(
                        call(
                                        "POST",
                                        EvidenceSecurity.ROOT,
                                        gatewaySecret,
                                        BRANCH,
                                        body,
                                        "X-User-Id",
                                        UUID.randomUUID().toString(),
                                        "X-User-Role",
                                        "OWNER")
                                .statusCode())
                .isEqualTo(401);
        var forged =
                HttpRequest.newBuilder(
                                URI.create("http://localhost:" + port + EvidenceSecurity.ROOT))
                        .header("X-Internal-Secret", secret)
                        .header("X-Tenant-Id", UUID.randomUUID().toString())
                        .header("X-Branch-Id", BRANCH.toString())
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build();
        assertThat(http.send(forged, HttpResponse.BodyHandlers.ofString()).statusCode())
                .isEqualTo(403);
    }

    @Test
    void tcpStrictSchemaDuplicateKeysAndUnknownFieldsRejectBeforeLedger() throws Exception {
        var body = capture();
        body.put("approvedBy", UUID.randomUUID().toString());
        assertThat(
                        call("POST", EvidenceSecurity.ROOT, secret, BRANCH, body.toString())
                                .statusCode())
                .isEqualTo(400);
        assertThat(
                        call(
                                        "POST",
                                        EvidenceSecurity.ROOT,
                                        secret,
                                        BRANCH,
                                        "{\"schemaVersion\":1,\"schemaVersion\":1}")
                                .statusCode())
                .isEqualTo(400);
        var dup = capture();
        dup.withArray("selectedOptionItemIds").add(option.toString());
        assertThat(call("POST", EvidenceSecurity.ROOT, secret, BRANCH, dup.toString()).statusCode())
                .isEqualTo(400);
    }

    // A proxy forwards the real request to the real server, observes the committed
    // response, then closes its downstream socket without returning an HTTP ACK.
    void loseAck(String path, String body, String... headers) throws Exception {
        try (var listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                var pool = Executors.newSingleThreadExecutor()) {
            var forwarded =
                    pool.submit(
                            () -> {
                                try (var downstream = listener.accept()) {
                                    var stream = downstream.getInputStream();
                                    var received = new ByteArrayOutputStream();
                                    int ch;
                                    while ((ch = stream.read()) != -1) {
                                        received.write(ch);
                                        if (received.toString(StandardCharsets.US_ASCII)
                                                .endsWith("\r\n\r\n")) {
                                            break;
                                        }
                                    }
                                    String head = received.toString(StandardCharsets.US_ASCII);
                                    int length =
                                            Integer.parseInt(
                                                    head.split("Content-Length: ")[1]
                                                            .split("\r\n")[0]);
                                    String actual =
                                            new String(
                                                    stream.readNBytes(length),
                                                    StandardCharsets.UTF_8);
                                    return call("POST", path, secret, BRANCH, actual, headers)
                                            .statusCode();
                                }
                            });
            try (var client =
                    new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort())) {
                client.setSoTimeout(15000);
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                client.getOutputStream()
                        .write(
                                ("POST / HTTP/1.1\r\nHost: localhost\r\nContent-Length: "
                                                + bytes.length
                                                + "\r\n\r\n")
                                        .getBytes(StandardCharsets.US_ASCII));
                client.getOutputStream().write(bytes);
                client.getOutputStream().flush();
                assertThat(client.getInputStream().read()).isEqualTo(-1);
            }
            assertThat(forwarded.get(15, TimeUnit.SECONDS)).isEqualTo(201);
        }
    }

    @Test
    void tcpDroppedCaptureAndClaimAckRecoverExactReceipts() throws Exception {
        var input = capture();
        loseAck(EvidenceSecurity.ROOT, input.toString());
        root.update("update " + schema + ".products set status='INACTIVE' where id=?", product);
        var replay = call("POST", EvidenceSecurity.ROOT, secret, BRANCH, input.toString());
        assertThat(replay.statusCode()).isEqualTo(200);
        var r = service.capture(SCOPE, input);
        var c = claim(input, r);
        String path = EvidenceSecurity.ROOT + "/" + evidence(r) + "/binding-claims";
        loseAck(path, c.toString(), "If-Match", r.etag());
        var retried = call("POST", path, secret, BRANCH, c.toString(), "If-Match", r.etag());
        assertThat(retried.statusCode()).isEqualTo(200);
        assertThat(
                        root.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".catalog_evidence_audit where request_id=? and"
                                        + " principal_id is not null",
                                Integer.class,
                                UUID.fromString(input.path("requestId").asText())))
                .isEqualTo(2);
    }

    @Test
    void transientGraphFailureLeavesNoPartialEvidenceAndRecoversSameIdentity() {
        var input = capture();
        var broken =
                new EvidenceGraphReader(db) {
                    @Override
                    protected void afterVariantRead() {
                        throw new EvidenceFailure(503, "AUTHORITY_UNAVAILABLE");
                    }
                };
        fails(
                "AUTHORITY_UNAVAILABLE",
                () ->
                        fixtureService(settings(Duration.ofMinutes(1)), broken)
                                .capture(SCOPE, input));
        assertThat(
                        root.queryForObject(
                                "select state from "
                                        + schema
                                        + ".catalog_evidence_requests where request_id=?",
                                String.class,
                                UUID.fromString(input.path("requestId").asText())))
                .isEqualTo("RECEIVED");
        assertThat(
                        root.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".catalog_owner_evidence where request_id=?",
                                Integer.class,
                                UUID.fromString(input.path("requestId").asText())))
                .isZero();
        assertThat(service.capture(SCOPE, input).created()).isTrue();
    }

    @Test
    void validScopeCannotInsertForeignBranchAndTerminalLedgerCannotChange() {
        var input = capture();
        service.capture(SCOPE, input);
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            db.queryForObject(
                                                    "select"
                                                        + " set_config('bf.evidence_tenant',?,true)",
                                                    String.class,
                                                    TENANT.toString());
                                            db.queryForObject(
                                                    "select"
                                                        + " set_config('bf.evidence_branch',?,true)",
                                                    String.class,
                                                    BRANCH.toString());
                                            return db.update(
                                                    "insert into"
                                                        + " catalog_evidence_requests(tenant_id,branch_id,request_id,"
                                                        + "request_hash,canonical_request)"
                                                        + " values(?,?,?,?,'{}')",
                                                    TENANT,
                                                    OTHER_BRANCH,
                                                    UUID.randomUUID(),
                                                    "a".repeat(64));
                                        }))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(
                        () ->
                                root.update(
                                        "update "
                                                + schema
                                                + ".catalog_evidence_requests set"
                                                + " state='RECEIVED',evidence_id=null where"
                                                + " request_id=?",
                                        UUID.fromString(input.path("requestId").asText())))
                .isInstanceOf(DataAccessException.class);
        assertThat(
                        db.queryForObject(
                                "select count(*) from catalog_evidence_requests", Integer.class))
                .isZero();
    }

    @Test
    void freshV4MigrationCreatesNoEvidence() {
        String fresh = "cat_fresh_" + UUID.randomUUID().toString().replace("-", "");
        try {
            var result =
                    Flyway.configure()
                            .dataSource(admin)
                            .schemas(fresh)
                            .defaultSchema(fresh)
                            .locations("classpath:db/migration")
                            .target("4")
                            .load()
                            .migrate();
            assertThat(result.migrationsExecuted).isEqualTo(4);
            assertThat(
                            root.queryForObject(
                                    "select count(*) from " + fresh + ".catalog_owner_evidence",
                                    Integer.class))
                    .isZero();
        } finally {
            root.execute("drop schema if exists " + fresh + " cascade");
        }
    }

    @Test
    void freshLatestMigrationCreatesNoEvidence() {
        String fresh = "cat_fresh_" + UUID.randomUUID().toString().replace("-", "");
        try {
            var flyway =
                    Flyway.configure()
                            .dataSource(admin)
                            .schemas(fresh)
                            .defaultSchema(fresh)
                            .locations("classpath:db/migration")
                            .load();
            var result = flyway.migrate();
            assertThat(result.success).isTrue();
            assertThat(result.migrationsExecuted).isGreaterThan(0);
            assertThat(flyway.info().pending()).isEmpty();
            assertThat(
                            root.queryForObject(
                                    "select count(*) from " + fresh + ".catalog_owner_evidence",
                                    Integer.class))
                    .isZero();
        } finally {
            root.execute("drop schema if exists " + fresh + " cascade");
        }
    }

    @Test
    void rotatedCredentialForSamePrincipalRecoversExistingReceipt() throws Exception {
        var input = capture();
        var first = call("POST", EvidenceSecurity.ROOT, secret, BRANCH, input.toString());
        var rotated = call("POST", EvidenceSecurity.ROOT, rotatedSecret, BRANCH, input.toString());
        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(rotated.statusCode()).isEqualTo(200);
        assertThat(stored(first.body()).get("data")).isEqualTo(stored(rotated.body()).get("data"));
        assertThat(
                        call(
                                        "POST",
                                        EvidenceSecurity.ROOT,
                                        disabledSecret,
                                        BRANCH,
                                        input.toString())
                                .statusCode())
                .isEqualTo(401);
    }

    @Test
    void captureAndClaimCommitIndependentlyOfAmbientRollback() {
        var input = capture();
        var captured =
                tx.execute(
                        status -> {
                            db.queryForObject(
                                    "select set_config('bf.evidence_tenant',?,true)",
                                    String.class,
                                    TENANT.toString());
                            db.queryForObject(
                                    "select set_config('bf.evidence_branch',?,true)",
                                    String.class,
                                    OTHER_BRANCH.toString());
                            var receipt = service.capture(SCOPE, input);
                            assertThat(
                                            db.queryForObject(
                                                    "select current_setting('bf.evidence_branch')",
                                                    String.class))
                                    .isEqualTo(OTHER_BRANCH.toString());
                            status.setRollbackOnly();
                            return receipt;
                        });
        assertThat(service.get(SCOPE, evidence(captured)).data()).isEqualTo(captured.data());
        var command = claim(input, captured);
        var claimed =
                tx.execute(
                        status -> {
                            var receipt =
                                    service.claim(
                                            SCOPE, evidence(captured), command, captured.etag());
                            status.setRollbackOnly();
                            return receipt;
                        });
        assertThat(
                        service.getClaim(
                                        SCOPE,
                                        evidence(captured),
                                        UUID.fromString(command.path("claimRequestId").asText()))
                                .data())
                .isEqualTo(claimed.data());
        assertThat(
                        root.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".catalog_evidence_audit where request_id=?",
                                Integer.class,
                                UUID.fromString(input.path("requestId").asText())))
                .isEqualTo(2);
    }

    @Test
    void injectedStorageRetriesUseFreshScopedRepeatableReadTransactions() {
        var attempts = new ArrayList<String>();
        var reader =
                new EvidenceGraphReader(db) {
                    @Override
                    protected void afterVariantRead() {
                        attempts.add(
                                db.queryForObject("select txid_current()::text", String.class));
                        assertThat(db.queryForObject("show transaction_isolation", String.class))
                                .isEqualTo("repeatable read");
                        assertThat(
                                        db.queryForObject(
                                                "select current_setting('bf.evidence_tenant')",
                                                String.class))
                                .isEqualTo(TENANT.toString());
                        assertThat(
                                        db.queryForObject(
                                                "select current_setting('bf.evidence_branch')",
                                                String.class))
                                .isEqualTo(BRANCH.toString());
                        if (attempts.size() < 3) {
                            throw new DataAccessResourceFailureException(
                                    "QA injected serialization failure",
                                    new SQLException("QA", "40001"));
                        }
                    }
                };
        var input = capture();
        var receipt = fixtureService(settings(Duration.ofMinutes(1)), reader).capture(SCOPE, input);
        assertThat(attempts).hasSize(3).doesNotHaveDuplicates();
        assertThat(service.get(SCOPE, evidence(receipt)).data()).isEqualTo(receipt.data());
        assertThat(
                        root.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".catalog_owner_evidence where request_id=?",
                                Integer.class,
                                UUID.fromString(input.path("requestId").asText())))
                .isEqualTo(1);
        assertThat(
                        root.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".catalog_evidence_audit where request_id=?",
                                Integer.class,
                                UUID.fromString(input.path("requestId").asText())))
                .isEqualTo(1);
    }

    @Test
    void rejectedAndUnavailableCapturesRestoreAmbientScopeWithoutPartialHistory() {
        var rejected = capture();
        var unavailable = capture();
        root.update("update " + schema + ".option_items set is_active=false where id=?", option);
        tx.execute(
                status -> {
                    db.queryForObject(
                            "select set_config('bf.evidence_tenant',?,true)",
                            String.class,
                            TENANT.toString());
                    db.queryForObject(
                            "select set_config('bf.evidence_branch',?,true)",
                            String.class,
                            OTHER_BRANCH.toString());
                    fails("OPTION_SELECTION_INVALID", () -> service.capture(SCOPE, rejected));
                    fails(
                            "EVIDENCE_ADMISSION_UNCONFIGURED",
                            () ->
                                    fixtureService(new EvidenceSettings(null, null, null))
                                            .capture(SCOPE, unavailable));
                    assertThat(
                                    db.queryForObject(
                                            "select current_setting('bf.evidence_branch')",
                                            String.class))
                            .isEqualTo(OTHER_BRANCH.toString());
                    assertThat(
                                    db.queryForObject(
                                            "select count(*) from catalog_evidence_requests",
                                            Integer.class))
                            .isZero();
                    status.setRollbackOnly();
                    return null;
                });
        UUID rejectedId = UUID.fromString(rejected.path("requestId").asText());
        UUID unavailableId = UUID.fromString(unavailable.path("requestId").asText());
        assertThat(
                        root.queryForObject(
                                "select state from "
                                        + schema
                                        + ".catalog_evidence_requests where request_id=?",
                                String.class,
                                rejectedId))
                .isEqualTo("REJECTED");
        assertThat(
                        root.queryForObject(
                                "select state from "
                                        + schema
                                        + ".catalog_evidence_requests where request_id=?",
                                String.class,
                                unavailableId))
                .isEqualTo("RECEIVED");
        assertThat(
                        root.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".catalog_owner_evidence where request_id in (?,?)",
                                Integer.class,
                                rejectedId,
                                unavailableId))
                .isZero();
        assertThat(
                        root.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".catalog_evidence_audit where request_id=?",
                                Integer.class,
                                rejectedId))
                .isEqualTo(1);
        assertThat(
                        root.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".catalog_evidence_audit where request_id=?",
                                Integer.class,
                                unavailableId))
                .isZero();
        assertThat(
                        db.queryForObject(
                                "select count(*) from catalog_evidence_requests", Integer.class))
                .isZero();
    }

    @Test
    void injectedUniqueFailureExhaustionAndAbsentBudgetLeaveRecoverableReceived() {
        for (Integer budget : new Integer[] {null, 2}) {
            var input = capture();
            var attempts = new ArrayList<String>();
            var reader =
                    new EvidenceGraphReader(db) {
                        @Override
                        protected void afterVariantRead() {
                            attempts.add(
                                    db.queryForObject("select txid_current()::text", String.class));
                            throw new DataAccessResourceFailureException(
                                    "QA injected unique failure", new SQLException("QA", "23505"));
                        }
                    };
            var config =
                    new EvidenceSettings(
                            null, settings(Duration.ofMinutes(1)).admissions(), budget);
            fails(
                    "RETRYABLE_STORAGE_FAILURE",
                    () -> fixtureService(config, reader).capture(SCOPE, input));
            assertThat(attempts).hasSize(budget == null ? 1 : budget).doesNotHaveDuplicates();
            UUID request = UUID.fromString(input.path("requestId").asText());
            assertThat(
                            root.queryForObject(
                                    "select state from "
                                            + schema
                                            + ".catalog_evidence_requests where request_id=?",
                                    String.class,
                                    request))
                    .isEqualTo("RECEIVED");
            assertThat(
                            root.queryForObject(
                                    "select count(*) from "
                                            + schema
                                            + ".catalog_owner_evidence where request_id=?",
                                    Integer.class,
                                    request))
                    .isZero();
            assertThat(
                            root.queryForObject(
                                    "select count(*) from "
                                            + schema
                                            + ".catalog_evidence_audit where request_id=?",
                                    Integer.class,
                                    request))
                    .isZero();
            assertThat(service.capture(SCOPE, input).created()).isTrue();
        }
        var invalid = capture();
        fails(
                "RETRYABLE_STORAGE_FAILURE",
                () -> fixtureService(new EvidenceSettings(null, null, 0)).capture(SCOPE, invalid));
        assertThat(
                        root.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".catalog_evidence_requests where request_id=?",
                                Integer.class,
                                UUID.fromString(invalid.path("requestId").asText())))
                .isZero();
    }

    @Test
    void legacyPreExtractionReceiptsReplayWithoutLiveGraphOrAdmission() {
        // Captured by the original service on PostgreSQL before extraction; synthetic QA data only.
        var golden = stored(GOLDEN);
        var input = (ObjectNode) golden.path("captureRequest");
        var command = (ObjectNode) golden.path("claimRequest");
        String bytes = golden.path("evidence").asText(),
                digest = golden.path("evidenceDigest").asText();
        String claimBytes = golden.path("claim").asText(),
                claimDigest = golden.path("claimDigest").asText();
        var payload = stored(bytes);
        var claimPayload = stored(claimBytes);
        UUID tenant = UUID.fromString(payload.at("/scope/tenantId").asText());
        UUID branch = UUID.fromString(payload.at("/scope/branchId").asText());
        UUID request = UUID.fromString(input.path("requestId").asText());
        UUID evidenceId = UUID.fromString(payload.path("evidenceId").asText());
        UUID claimRequest = UUID.fromString(command.path("claimRequestId").asText());
        var legacyScope = new EvidenceSettings.Scope(tenant, branch);
        var captureEnvelope = object().put("method", "POST").put("path", EvidenceSecurity.ROOT);
        captureEnvelope.set("scope", payload.path("scope"));
        captureEnvelope.set("body", input);
        var claimEnvelope =
                object().put("method", "POST")
                        .put("path", EvidenceSecurity.ROOT + "/" + evidenceId + "/binding-claims")
                        .put("ifMatch", "\"ce1:" + digest + "\"");
        claimEnvelope.set("scope", payload.path("scope"));
        claimEnvelope.set("body", command);
        root.update(
                "insert into "
                        + schema
                        + ".catalog_evidence_requests(tenant_id,branch_id,request_id,request_hash,canonical_request)"
                        + " values(?,?,?,?,?)",
                tenant,
                branch,
                request,
                payload.path("requestHash").asText(),
                canonical(captureEnvelope));
        root.update(
                "insert into "
                        + schema
                        + ".catalog_owner_evidence(tenant_id,branch_id,evidence_id,request_id,binding_request_id,"
                        + "order_id,send_part_id,digest,canonical_json,captured_at,expires_at)"
                        + " values(?,?,?,?,?,?,?,?,?,?,?)",
                tenant,
                branch,
                evidenceId,
                request,
                UUID.fromString(input.path("bindingRequestId").asText()),
                UUID.fromString(input.path("orderId").asText()),
                UUID.fromString(input.path("sendPartId").asText()),
                digest,
                bytes,
                Timestamp.from(Instant.parse(payload.path("capturedAt").asText())),
                Timestamp.from(Instant.parse(payload.path("expiresAt").asText())));
        root.update(
                "update "
                        + schema
                        + ".catalog_evidence_requests set state='CAPTURED',evidence_id=? where"
                        + " request_id=?",
                evidenceId,
                request);
        root.update(
                "insert into "
                        + schema
                        + ".catalog_evidence_claims(tenant_id,branch_id,claim_request_id,claim_id,evidence_id,request_hash,"
                        + "canonical_request,binding_request_id,order_id,send_part_id,"
                        + "binding_content_digest,digest,canonical_json,claimed_at)"
                        + " values(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                tenant,
                branch,
                claimRequest,
                UUID.fromString(claimPayload.path("claimId").asText()),
                evidenceId,
                claimPayload.path("requestHash").asText(),
                canonical(claimEnvelope),
                UUID.fromString(input.path("bindingRequestId").asText()),
                UUID.fromString(input.path("orderId").asText()),
                UUID.fromString(input.path("sendPartId").asText()),
                command.path("bindingContentDigest").asText(),
                claimDigest,
                claimBytes,
                Timestamp.from(Instant.parse(claimPayload.path("claimedAt").asText())));
        var noAdmission = fixtureService(new EvidenceSettings(null, null, null));
        String etag = "\"ce1:" + digest + "\"";
        var captured = noAdmission.capture(legacyScope, input);
        var claimed = noAdmission.claim(legacyScope, evidenceId, command, etag);
        assertThat(captured.created()).isFalse();
        assertThat(captured.etag()).isEqualTo(etag);
        assertThat(captured.data().get("canonicalJson")).isEqualTo(bytes);
        assertThat(captured.data().get("digest")).isEqualTo(digest);
        assertThat(claimed.created()).isFalse();
        assertThat(claimed.etag()).isEqualTo("\"cc1:" + claimDigest + "\"");
        assertThat(claimed.data().get("canonicalJson")).isEqualTo(claimBytes);
        assertThat(claimed.data().get("digest")).isEqualTo(claimDigest);
        assertThat(noAdmission.get(legacyScope, evidenceId).data()).isEqualTo(captured.data());
        assertThat(noAdmission.getClaim(legacyScope, evidenceId, claimRequest).data())
                .isEqualTo(claimed.data());
        assertThat(
                        root.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".catalog_evidence_audit where request_id=?",
                                Integer.class,
                                request))
                .isZero();
    }

    private static final String GOLDEN =
            """
            {
              "captureRequest": {
                "schemaVersion": 1,
                "requestId": "9b947abc-d01d-4fce-9d15-f7cfa7e52f4f",
                "bindingRequestId": "1f0a6f66-1d22-4d1b-8944-2fe7ef9aa4c5",
                "orderId": "57ac08ed-306b-49cb-96db-1ea1de06dd1c",
                "sendPartId": "abba0e7a-735b-4560-bff4-ad2ea615d45d",
                "variantId": "1b02e476-1357-4390-8be8-153cc24de760",
                "quantity": 1,
                "selectedOptionItemIds": [
                  "753a702c-e8cf-4703-9d82-2312e1f17ef2"
                ]
              },
              "claimRequest": {
                "schemaVersion": 1,
                "claimRequestId": "5a040a62-58c6-4dfa-8525-55a3308f78c1",
                "bindingRequestId": "1f0a6f66-1d22-4d1b-8944-2fe7ef9aa4c5",
                "orderId": "57ac08ed-306b-49cb-96db-1ea1de06dd1c",
                "sendPartId": "abba0e7a-735b-4560-bff4-ad2ea615d45d",
                "evidenceDigest": "73ef8fb98f511a07947a05a1755b207e9a0aa6a1f51c6d71580603b220922ab8",
                "bindingContentDigest": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
              },
              "evidence": "{\\"admissionApprovalReference\\":\\"QA-only-explicit-fixture\\",\\"admissionPolicy\
            Revision\\":\\"1\\",\\"canonicalizationRevision\\":\\"BF_US18_CANON_V2\\",\\"capturedAt\\":\\"2026\
            -11-24T02:17:32.395759000Z\\",\\"evidenceId\\":\\"fb2cf4e7-521c-43a6-9f4f-14dfd847bf82\\",\\"expir\
            esAt\\":\\"2026-11-24T02:47:32.395759000Z\\",\\"ownerGraph\\":{\\"groups\\":[{\\"active\\":true,\
            \\"maxSelect\\":1,\\"minSelect\\":0,\\"optionGroupId\\":\\"923c3ca1-f974-43d5-bb39-6808db760405\\"\
            ,\\"options\\":[{\\"active\\":true,\\"isDefault\\":false,\\"optionItemId\\":\\"753a702c-e8cf-4703-\
            9d82-2312e1f17ef2\\",\\"topping\\":true}],\\"required\\":false,\\"selectionType\\":\\"SINGLE\\"}],\
            \\"productId\\":\\"8f92809f-b6b7-42c3-8dc8-90956d87b963\\",\\"productStatus\\":\\"ACTIVE\\",\\"var\
            iantActive\\":true,\\"variantId\\":\\"1b02e476-1357-4390-8be8-153cc24de760\\"},\\"purpose\\":{\\"b\
            indingRequestId\\":\\"1f0a6f66-1d22-4d1b-8944-2fe7ef9aa4c5\\",\\"orderId\\":\\"57ac08ed-306b-49cb-\
            96db-1ea1de06dd1c\\",\\"quantity\\":1,\\"selectedOptionItemIds\\":[\\"753a702c-e8cf-4703-9d82-2312\
            e1f17ef2\\"],\\"sendPartId\\":\\"abba0e7a-735b-4560-bff4-ad2ea615d45d\\",\\"variantId\\":\\"1b02e4\
            76-1357-4390-8be8-153cc24de760\\"},\\"requestHash\\":\\"6f07f44eb042b16099e617e6749aca563ee8be71a6\
            0632e2e0bd776c5179f450\\",\\"requestId\\":\\"9b947abc-d01d-4fce-9d15-f7cfa7e52f4f\\",\\"revision\
            \\":\\"1\\",\\"schemaVersion\\":1,\\"scope\\":{\\"branchId\\":\\"d15e2a22-1418-4eb4-9b7b-1a4ec0f68\
            949\\",\\"tenantId\\":\\"974c668b-7c59-4aad-89ae-dc27844eef58\\"}}",
              "evidenceDigest": "73ef8fb98f511a07947a05a1755b207e9a0aa6a1f51c6d71580603b220922ab8",
              "claim": "{\\"bindingContentDigest\\":\\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\
            aaaaaaaaa\\",\\"bindingRequestId\\":\\"1f0a6f66-1d22-4d1b-8944-2fe7ef9aa4c5\\",\\"canonicalization\
            Revision\\":\\"BF_US18_CANON_V2\\",\\"claimId\\":\\"274281b9-3d4a-4639-b2ff-5712a4e3afac\\",\\"cla\
            imRequestId\\":\\"5a040a62-58c6-4dfa-8525-55a3308f78c1\\",\\"claimedAt\\":\\"2026-11-24T02:17:32.4\
            26408000Z\\",\\"evidenceDigest\\":\\"73ef8fb98f511a07947a05a1755b207e9a0aa6a1f51c6d71580603b220922\
            ab8\\",\\"evidenceId\\":\\"fb2cf4e7-521c-43a6-9f4f-14dfd847bf82\\",\\"orderId\\":\\"57ac08ed-306b-\
            49cb-96db-1ea1de06dd1c\\",\\"requestHash\\":\\"a912515dc15850010c703cf1f9e534f5f646c35328593418238\
            8661b3683c0a0\\",\\"schemaVersion\\":1,\\"scope\\":{\\"branchId\\":\\"d15e2a22-1418-4eb4-9b7b-1a4e\
            c0f68949\\",\\"tenantId\\":\\"974c668b-7c59-4aad-89ae-dc27844eef58\\"},\\"sendPartId\\":\\"abba0e7\
            a-735b-4560-bff4-ad2ea615d45d\\"}",
              "claimDigest": "bae971ac4d7bf642a0e9015a4158ac9ee325ff0a1ada5e79b628e829da167f33"
            }
            """;

    @Test
    void scopedTransactionsRestoreConnectionAndAmbientContextAfterRetryAndFailure() {
        var transactions = new EvidenceTransactions(db, settings(Duration.ofMinutes(1)));
        var identities = new ArrayList<String>();
        tx.execute(
                outer -> {
                    db.queryForObject(
                            "select set_config('bf.evidence_tenant',?,true)",
                            String.class,
                            TENANT.toString());
                    db.queryForObject(
                            "select set_config('bf.evidence_branch',?,true)",
                            String.class,
                            OTHER_BRANCH.toString());
                    String outerId = db.queryForObject("select txid_current()::text", String.class);
                    transactions.readCommitted(
                            SCOPE,
                            () -> {
                                assertThat(
                                                db.queryForObject(
                                                        "show transaction_isolation", String.class))
                                        .isEqualTo("read committed");
                                assertThat(
                                                db.queryForObject(
                                                        "show transaction_read_only", String.class))
                                        .isEqualTo("off");
                                identities.add(
                                        db.queryForObject(
                                                "select txid_current()::text", String.class));
                                return null;
                            });
                    transactions.repeatableRead(
                            new EvidenceSettings.Scope(TENANT, OTHER_BRANCH),
                            () -> {
                                identities.add(
                                        db.queryForObject(
                                                "select txid_current()::text", String.class));
                                assertThat(
                                                db.queryForObject(
                                                        "select"
                                                            + " current_setting('bf.evidence_branch')",
                                                        String.class))
                                        .isEqualTo(OTHER_BRANCH.toString());
                                if (identities.size() < 4) {
                                    throw new DataAccessResourceFailureException(
                                            "QA injected deadlock",
                                            new SQLException("QA", "40P01"));
                                }
                                return null;
                            });
                    fails(
                            "QA_BUSINESS",
                            () ->
                                    transactions.readCommitted(
                                            SCOPE,
                                            () -> {
                                                throw new EvidenceFailure(409, "QA_BUSINESS");
                                            }));
                    assertThat(db.queryForObject("select txid_current()::text", String.class))
                            .isEqualTo(outerId);
                    assertThat(
                                    db.queryForObject(
                                            "select current_setting('bf.evidence_branch')",
                                            String.class))
                            .isEqualTo(OTHER_BRANCH.toString());
                    assertThat(identities)
                            .hasSize(4)
                            .doesNotHaveDuplicates()
                            .doesNotContain(outerId);
                    return null;
                });
        // Borrow multiple pooled connections: transaction-local GUCs cannot authorize later work.
        try (var first = db.getDataSource().getConnection();
                var second = db.getDataSource().getConnection()) {
            for (var connection : List.of(first, second)) {
                try (var statement = connection.createStatement();
                        var rows =
                                statement.executeQuery(
                                        "select"
                                            + " nullif(current_setting('bf.evidence_tenant',true),'')"
                                            + " is null and"
                                            + " nullif(current_setting('bf.evidence_branch',true),'')"
                                            + " is null")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getBoolean(1)).isTrue();
                }
            }
        } catch (SQLException exception) {
            throw new AssertionError(exception);
        }
        fails(
                "RETRYABLE_STORAGE_FAILURE",
                () ->
                        transactions.readCommitted(
                                SCOPE,
                                () ->
                                        new EvidenceRepository(db)
                                                .loadRequest(SCOPE, UUID.randomUUID(), false)));
        assertThat(
                        db.queryForObject(
                                "select count(*) from catalog_evidence_requests", Integer.class))
                .isZero();
    }

    @Test
    void captureAndClaimAuditFailuresRollbackTheirWholeTransition() {
        var repository =
                new EvidenceRepository(db) {
                    @Override
                    void appendAudit(
                            EvidenceSettings.Scope scope,
                            UUID request,
                            String action,
                            AuditActor actor) {
                        super.appendAudit(scope, request, action, actor);
                        throw new EvidenceFailure(503, "QA_AFTER_AUDIT");
                    }
                };
        var failing =
                new EvidenceService(
                        repository,
                        new EvidenceTransactions(db, settings(Duration.ofMinutes(1))),
                        settings(Duration.ofMinutes(1)));
        var input = capture();
        UUID request = UUID.fromString(input.path("requestId").asText());
        fails("QA_AFTER_AUDIT", () -> failing.capture(SCOPE, input));
        assertThat(
                        root.queryForObject(
                                "select state from "
                                        + schema
                                        + ".catalog_evidence_requests where request_id=?",
                                String.class,
                                request))
                .isEqualTo("RECEIVED");
        assertThat(
                        root.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".catalog_owner_evidence where request_id=?",
                                Integer.class,
                                request))
                .isZero();
        assertThat(
                        root.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".catalog_evidence_audit where request_id=?",
                                Integer.class,
                                request))
                .isZero();
        var captured = service.capture(SCOPE, input);
        var command = claim(input, captured);
        fails(
                "QA_AFTER_AUDIT",
                () -> failing.claim(SCOPE, evidence(captured), command, captured.etag()));
        assertThat(
                        root.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".catalog_evidence_claims where evidence_id=?",
                                Integer.class,
                                evidence(captured)))
                .isZero();
        assertThat(
                        root.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".catalog_evidence_audit where request_id=?",
                                Integer.class,
                                request))
                .isEqualTo(1);
        assertThat(service.claim(SCOPE, evidence(captured), command, captured.etag()).created())
                .isTrue();
    }

    @Test
    void firstClaimChecksClockAfterWaitingForParentLock() throws Exception {
        var input = capture();
        var captured = fixtureService(settings(Duration.ofSeconds(2))).capture(SCOPE, input);
        var command = claim(input, captured);
        UUID request = UUID.fromString(input.path("requestId").asText());
        var parent = new TransactionTemplate(new DataSourceTransactionManager(admin));
        try (var pool = Executors.newSingleThreadExecutor()) {
            var pending =
                    parent.execute(
                            status -> {
                                root.queryForObject(
                                        "select request_id from "
                                                + schema
                                                + ".catalog_evidence_requests where request_id=?"
                                                + " for update",
                                        UUID.class,
                                        request);
                                var result =
                                        pool.submit(
                                                () -> {
                                                    try {
                                                        service.claim(
                                                                SCOPE,
                                                                evidence(captured),
                                                                command,
                                                                captured.etag());
                                                        return "UNEXPECTED_SUCCESS";
                                                    } catch (EvidenceFailure failure) {
                                                        return failure.code;
                                                    }
                                                });
                                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                                boolean blocked = false;
                                while (System.nanoTime() < deadline) {
                                    blocked =
                                            Boolean.TRUE.equals(
                                                    root.queryForObject(
                                                            "select exists(select 1 from"
                                                                + " pg_stat_activity where"
                                                                + " usename=? and"
                                                                + " wait_event_type='Lock' and"
                                                                + " cardinality(pg_blocking_pids(pid))>0)",
                                                            Boolean.class,
                                                            role));
                                    if (blocked) {
                                        break;
                                    }
                                    Thread.yield();
                                }
                                assertThat(blocked)
                                        .as("claim observed waiting on parent lock")
                                        .isTrue();
                                // Wait for the DB admission deadline, not a fixed synchronization
                                // sleep.
                                root.queryForObject(
                                        "select pg_sleep(greatest(0,extract(epoch from"
                                                + " (?::timestamptz-clock_timestamp())))+0.001)",
                                        Object.class,
                                        captured.data().get("expiresAt"));
                                return result;
                            });
            assertThat(pending.get(10, TimeUnit.SECONDS)).isEqualTo("EVIDENCE_ADMISSION_EXPIRED");
        }
        assertThat(
                        root.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".catalog_evidence_claims where evidence_id=?",
                                Integer.class,
                                evidence(captured)))
                .isZero();
        assertThat(
                        root.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".catalog_evidence_audit where request_id=?",
                                Integer.class,
                                request))
                .isEqualTo(1);
    }

    @Test
    void quoteValidSelectionPreservesConfiguredSnapshots() throws Exception {
        UUID configuredPrepArea = UUID.randomUUID();
        root.update(
                "update "
                        + schema
                        + ".products set vat_rate=8,prep_area_id=?,updated_at=? where id=?",
                configuredPrepArea,
                Timestamp.from(Instant.EPOCH),
                product);
        setFixtureVariantPrice();
        root.update("update " + schema + ".option_items set price_delta=5000 where id=?", option);
        var before = ownerQueryDatabaseSnapshot();
        var input = object().put("variantId", variant.toString()).put("quantity", 2);
        input.putArray("optionItemIds").add(option.toString());
        var response =
                call(
                        "POST",
                        "/internal/catalog/sales-quote",
                        quoteSecret,
                        BRANCH,
                        input.toString(),
                        "Content-Type",
                        "application/json");
        assertThat(response.statusCode()).isEqualTo(200);
        var data = stored(response.body()).path("data");
        assertThat(data.path("unitPriceSnapshot").asInt()).isEqualTo(45000);
        assertThat(data.path("vatRate").asInt()).isEqualTo(8);
        assertThat(data.path("prepAreaId").asText()).isEqualTo(configuredPrepArea.toString());
        assertThat(data.path("revision").asText()).isEqualTo("v0");
        assertThat(data.at("/options/0/priceDeltaSnapshot").asInt()).isEqualTo(5000);
        assertThat(data.path("options").size()).isEqualTo(1);
        assertThat(ownerQueryDatabaseSnapshot()).isEqualTo(before);
        assertQuote(quoteInput(quoteOption(TENANT, group, false)), 200);
        assertQuote(quoteInput(), 200);
    }

    private static final String QUOTE_PATH = "/internal/catalog/sales-quote";

    private ObjectNode quoteInput(UUID... selected) {
        var input = object().put("variantId", variant.toString()).put("quantity", 2);
        var options = input.putArray("optionItemIds");
        for (UUID id : selected) {
            if (id == null) {
                options.addNull();
            } else {
                options.add(id.toString());
            }
        }
        return input;
    }

    private Map<String, String> quoteDatabaseSnapshot() {
        var snapshot = new LinkedHashMap<String, String>();
        for (String table :
                root.queryForList(
                        "select table_name from information_schema.tables where table_schema=? and"
                                + " table_type='BASE TABLE' order by table_name",
                        String.class,
                        schema)) {
            if (!table.matches("[a-z_0-9]+")) {
                throw new AssertionError("Unexpected fixture table name");
            }
            snapshot.put(
                    table,
                    root.queryForObject(
                            "select coalesce(jsonb_agg(j order by j::text)::text,'[]') from (select"
                                    + " to_jsonb(t) j from "
                                    + schema
                                    + "."
                                    + table
                                    + " t) snapshot",
                            String.class));
        }
        return snapshot;
    }

    private HttpResponse<String> assertQuote(ObjectNode input, int expected) throws Exception {
        var before = quoteDatabaseSnapshot();
        var response =
                call(
                        "POST",
                        QUOTE_PATH,
                        quoteSecret,
                        BRANCH,
                        input.toString(),
                        "Content-Type",
                        "application/json");
        assertThat(response.statusCode()).as("quote status").isEqualTo(expected);
        assertThat(stored(response.body()).path("success").asBoolean()).isEqualTo(expected == 200);
        assertThat(quoteDatabaseSnapshot()).isEqualTo(before);
        return response;
    }

    private UUID quoteGroup(UUID tenant, String type, int min, int max, boolean required) {
        UUID id = UUID.randomUUID();
        root.update(
                "insert into "
                        + schema
                        + ".option_groups(id,tenant_id,group_code,group_name,selection_type,min_select,max_select,is_required)"
                        + " values(?,?,?,?,?,?,?,?)",
                id,
                tenant,
                id.toString().substring(0, 20),
                "QA quote group",
                type,
                min,
                max,
                required);
        return id;
    }

    private UUID quoteOption(UUID tenant, UUID parent, boolean topping) {
        UUID id = UUID.randomUUID();
        root.update(
                "insert into "
                        + schema
                        + ".option_items(id,tenant_id,option_group_id,item_code,item_name,price_delta,is_topping)"
                        + " values(?,?,?,?,?,5000,?)",
                id,
                tenant,
                parent,
                id.toString().substring(0, 20),
                "QA quote option",
                topping);
        return id;
    }

    private void quoteLink(UUID tenant, UUID parentProduct, UUID parentGroup) {
        root.update(
                "insert into "
                        + schema
                        + ".product_option_groups(id,tenant_id,product_id,option_group_id)"
                        + " values(?,?,?,?)",
                UUID.randomUUID(),
                tenant,
                parentProduct,
                parentGroup);
    }

    @Test
    void quoteSelectionRejectsUnlinkedAndForeignOptions() throws Exception {
        UUID unlinked = quoteGroup(TENANT, "SINGLE", 0, 1, false);
        assertQuote(quoteInput(quoteOption(TENANT, unlinked, false)), 400);
        UUID otherProduct = UUID.randomUUID();
        root.update(
                "insert into "
                        + schema
                        + ".products(id,tenant_id,category_id,product_code,product_name,price,unit)"
                        + " select ?,tenant_id,category_id,?,'QA other',price,unit from "
                        + schema
                        + ".products where id=?",
                otherProduct,
                otherProduct.toString(),
                product);
        quoteLink(TENANT, otherProduct, unlinked);
        assertQuote(quoteInput(quoteOption(TENANT, unlinked, true)), 400);
        UUID foreign = UUID.randomUUID(), foreignGroup = quoteGroup(foreign, "SINGLE", 0, 1, false);
        assertQuote(quoteInput(quoteOption(foreign, foreignGroup, true)), 400);
        assertQuote(quoteInput(UUID.randomUUID()), 400);
        root.update(
                "update " + schema + ".option_items set tenant_id=? where id=?", foreign, option);
        assertQuote(quoteInput(option), 400);
        root.update(
                "update " + schema + ".option_items set tenant_id=? where id=?", TENANT, option);
        root.update("update " + schema + ".products set tenant_id=? where id=?", foreign, product);
        assertQuote(quoteInput(option), 404);
        root.update("update " + schema + ".products set tenant_id=? where id=?", TENANT, product);
        root.update(
                "update " + schema + ".product_variants set tenant_id=? where id=?",
                foreign,
                variant);
        assertQuote(quoteInput(option), 404);
        root.update(
                "update " + schema + ".product_variants set tenant_id=? where id=?",
                TENANT,
                variant);
        root.update(
                "update " + schema + ".product_option_groups set tenant_id=? where product_id=?",
                foreign,
                product);
        assertQuote(quoteInput(option), 400);
    }

    @Test
    void quoteSelectionRejectsInactiveGroupsItemsAndParents() throws Exception {
        root.update(
                "update "
                        + schema
                        + ".option_groups set is_active=false,is_required=true where id=?",
                group);
        assertQuote(quoteInput(option), 400);
        assertQuote(quoteInput(), 200);
        root.update(
                "update "
                        + schema
                        + ".option_groups set is_active=true,is_required=false where id=?",
                group);
        root.update("update " + schema + ".option_items set is_active=false where id=?", option);
        assertQuote(quoteInput(option), 400);
        root.update("update " + schema + ".option_items set is_active=true where id=?", option);
        for (String status : List.of("INACTIVE", "OUT_OF_STOCK")) {
            root.update("update " + schema + ".products set status=? where id=?", status, product);
            assertQuote(quoteInput(option), 400);
        }
        root.update("update " + schema + ".products set status='ACTIVE' where id=?", product);
        root.update(
                "update " + schema + ".product_variants set is_active=false where id=?", variant);
        assertQuote(quoteInput(option), 400);
    }

    @Test
    void quoteSelectionEnforcesRequiredAndSingleCounts() throws Exception {
        root.update(
                "update " + schema + ".option_groups set is_required=true,min_select=0 where id=?",
                group);
        assertQuote(quoteInput(), 400);
        assertQuote(quoteInput(option), 200);
        UUID second = quoteOption(TENANT, group, false);
        assertQuote(quoteInput(option, second), 400);
        root.update("update " + schema + ".option_groups set max_select=5 where id=?", group);
        assertQuote(quoteInput(option, second), 400);
        assertQuote(quoteInput(option), 200);
    }

    @Test
    void quoteSelectionEnforcesMultiBoundsPerGroup() throws Exception {
        root.update(
                "update "
                        + schema
                        + ".option_groups set"
                        + " selection_type='MULTI',min_select=2,max_select=3,is_required=true where"
                        + " id=?",
                group);
        UUID second = quoteOption(TENANT, group, false),
                third = quoteOption(TENANT, group, true),
                fourth = quoteOption(TENANT, group, false);
        assertQuote(quoteInput(), 400);
        assertQuote(quoteInput(option), 400);
        assertQuote(quoteInput(option, second), 200);
        assertQuote(quoteInput(option, second, third), 200);
        assertQuote(quoteInput(option, second, third, fourth), 400);
        UUID otherGroup = quoteGroup(TENANT, "MULTI", 1, 2, true);
        quoteLink(TENANT, product, otherGroup);
        UUID otherItem = quoteOption(TENANT, otherGroup, false);
        assertQuote(quoteInput(option, second, third), 400);
        assertQuote(quoteInput(option, second, otherItem), 200);
    }

    @Test
    void quoteSelectionAllowsOptionalOmissionWithoutDefaults() throws Exception {
        root.update(
                "update "
                        + schema
                        + ".option_groups set"
                        + " selection_type='MULTI',min_select=2,max_select=3,is_required=false"
                        + " where id=?",
                group);
        root.update("update " + schema + ".option_items set is_default=true where id=?", option);
        var empty = assertQuote(quoteInput(), 200);
        assertThat(stored(empty.body()).at("/data/options").size()).isZero();
        assertQuote(quoteInput(option), 400);
        assertQuote(quoteInput(option, quoteOption(TENANT, group, false)), 200);
    }

    @Test
    void quoteSelectionRejectsDuplicateNullAndMalformedInputs() throws Exception {
        assertQuote(quoteInput(option, option), 400);
        assertQuote(quoteInput((UUID) null), 400);
        var missingList = quoteInput();
        missingList.putNull("optionItemIds");
        assertQuote(missingList, 400);
        assertQuote(quoteInput(option).put("quantity", 0), 400);
        var missingVariant = quoteInput(option);
        missingVariant.remove("variantId");
        assertQuote(missingVariant, 400);
        assertQuote(quoteInput(UUID.randomUUID()), 400);
    }

    @Test
    void quoteSelectionFailsClosedOnInvalidMetadata() throws Exception {
        root.update(
                "update " + schema + ".option_groups set selection_type='UNKNOWN' where id=?",
                group);
        var invalid = assertQuote(quoteInput(option), 500);
        assertThat(stored(invalid.body()).path("message").asText())
                .isEqualTo("An unexpected error occurred. Please try again later.");
        root.update(
                "update "
                        + schema
                        + ".option_groups set selection_type='MULTI',min_select=-1 where id=?",
                group);
        assertQuote(quoteInput(option), 500);
        root.update(
                "update "
                        + schema
                        + ".option_groups set selection_type='SINGLE',min_select=2,max_select=3"
                        + " where id=?",
                group);
        assertQuote(quoteInput(option), 500);
        root.update(
                "update "
                        + schema
                        + ".option_groups set min_select=0,max_select=0,is_required=true where"
                        + " id=?",
                group);
        assertQuote(quoteInput(), 500);
        root.update(
                "update "
                        + schema
                        + ".option_groups set"
                        + " min_select=0,max_select=1,is_required=false,tenant_id=? where id=?",
                UUID.randomUUID(),
                group);
        assertQuote(quoteInput(option), 500);
    }

    @Test
    void quoteSelectionMaterializesReadOnlyRepeatableReadWithoutOsiv() throws Exception {
        var before = quoteDatabaseSnapshot();
        assertThatThrownBy(() -> app.getBean(SalesQuoteSelectionService.class)
                .select(TENANT, variant, List.of(option))).isInstanceOf(ResourceNotFoundException.class);
        OwnerQuerySqlInspector.quoteObservations.clear();
        OwnerQuerySqlInspector.quoteCapturing = true;
        SalesQuoteSelectionService.Selection selected;
        try {
            TenantContextHolder.setTenantId(TENANT);
            selected =
                    app.getBean(SalesQuoteSelectionService.class)
                            .select(TENANT, variant, List.of(option));
        } finally {
            TenantContextHolder.clear();
            OwnerQuerySqlInspector.quoteCapturing = false;
        }
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThat(selected.variantId()).isEqualTo(variant);
        assertThat(selected.productId()).isEqualTo(product);
        assertThat(selected.options())
                .extracting(SalesQuoteSelectionService.Option::optionItemId)
                .containsExactly(option);
        assertThatThrownBy(() -> selected.options().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(OwnerQuerySqlInspector.quoteObservations)
                .isNotEmpty()
                .allMatch(value -> value.equals("repeatable read:on:true:true"));
        assertThat(quoteDatabaseSnapshot()).isEqualTo(before);
        assertQuote(quoteInput(option), 200);
    }

    @Test
    void quoteSelectionUsesCoherentSnapshotDuringCommittedMutation() throws Exception {
        var mutations = new AtomicInteger();
        OwnerQuerySqlInspector.quoteBeforeItems =
                () -> {
                    root.update(
                            "update " + schema + ".option_items set is_active=false where id=?",
                            option);
                    root.update(
                            "update " + schema + ".option_groups set max_select=0 where id=?",
                            group);
                    root.update(
                            "delete from "
                                    + schema
                                    + ".product_option_groups where product_id=? and"
                                    + " option_group_id=?",
                            product,
                            group);
                    mutations.incrementAndGet();
                };
        HttpResponse<String> response;
        try {
            response =
                    call(
                            "POST",
                            QUOTE_PATH,
                            quoteSecret,
                            BRANCH,
                            quoteInput(option).toString(),
                            "Content-Type",
                            "application/json");
        } finally {
            OwnerQuerySqlInspector.quoteBeforeItems = null;
        }
        assertThat(mutations.get()).isEqualTo(1);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(stored(response.body()).at("/data/options/0/optionItemId").asText())
                .isEqualTo(option.toString());
        assertThat(
                        root.queryForObject(
                                "select is_active from " + schema + ".option_items where id=?",
                                Boolean.class,
                                option))
                .isFalse();
        assertQuote(quoteInput(option), 400);
    }

    @Test
    void quoteAuthenticationScopeAndBranchAvailabilityRemainEnforced() throws Exception {
        var before = quoteDatabaseSnapshot();
        for (String credential : new String[] {null, "QA-wrong-secret", gatewaySecret, secret}) {
            assertThat(
                            call(
                                            "POST",
                                            QUOTE_PATH,
                                            credential,
                                            BRANCH,
                                            quoteInput(option).toString(),
                                            "Content-Type",
                                            "application/json")
                                    .statusCode())
                    .isEqualTo(401);
        }
        for (UUID tenant : new UUID[] {null, UUID.randomUUID()}) {
            var request =
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + QUOTE_PATH))
                            .header("X-Internal-Secret", quoteSecret)
                            .header("Content-Type", "application/json");
            if (tenant != null) {
                request.header("X-Tenant-Id", tenant.toString());
            }
            var response =
                    http.send(
                            request.POST(
                                            HttpRequest.BodyPublishers.ofString(
                                                    quoteInput(option).toString()))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(tenant == null ? 401 : 404);
        }
        assertThat(quoteDatabaseSnapshot()).isEqualTo(before);
        root.update(
                "insert into "
                        + schema
                        + ".product_branch_settings(tenant_id,branch_id,product_id,is_available,unavailable_reason)"
                        + " values(?,?,?,false,'OUT_OF_STOCK')",
                TENANT,
                BRANCH,
                product);
        assertQuote(quoteInput(option), 400);
        var afterSetting = quoteDatabaseSnapshot();
        assertThat(
                        call(
                                        "POST",
                                        QUOTE_PATH,
                                        quoteSecret,
                                        OTHER_BRANCH,
                                        quoteInput(option).toString(),
                                        "Content-Type",
                                        "application/json")
                                .statusCode())
                .isEqualTo(200);
        assertThat(quoteDatabaseSnapshot()).isEqualTo(afterSetting);
    }

    private void setFixtureVariantPrice() {
        new TransactionTemplate(new DataSourceTransactionManager(admin)).executeWithoutResult(tx -> {
            root.queryForMap("""
                    SELECT set_config('search_path',?,true) AS path,
                           set_config('bf.price_tenant',?,true) AS tenant,
                           set_config('bf.price_branch',?,true) AS branch,
                           set_config('bf.price_actor',?,true) AS actor
                    """, schema, TENANT.toString(), BRANCH.toString(), UUID.randomUUID().toString());
            root.update("update product_variants set base_price=45000 where id=?", variant);
        });
    }

    @Test
    void ownerOverridesBranchSaleWithoutChangingOtherBranchesOrToppingPrices() throws Exception {
        root.update("update " + schema + ".products set prep_area_id=? where id=?", UUID.randomUUID(), product);
        setFixtureVariantPrice();
        root.update("update " + schema + ".option_items set price_delta=5000 where id=?", option);
        String menuPath = "/api/v1/products/branch-menu";
        String productPath = "/api/v1/products/" + product + "/branch-menu";
        var owner = new String[] {"X-User-Role", "OWNER", "X-User-Id", UUID.randomUUID().toString(),
                "Content-Type", "application/json"};
        var cashier = new String[] {"X-User-Role", "CASHIER", "X-User-Id", UUID.randomUUID().toString(),
                "Content-Type", "application/json"};

        var baseline = call("GET", menuPath, gatewaySecret, BRANCH, null, owner);
        assertThat(baseline.statusCode()).isEqualTo(200);
        assertThat(stored(baseline.body()).at("/data/tenantId").asText()).isEqualTo(TENANT.toString());
        assertThat(stored(baseline.body()).at("/data/branchId").asText()).isEqualTo(BRANCH.toString());
        assertThat(call("PUT", productPath, gatewaySecret, BRANCH, "{\"priceOverride\":10}", cashier).statusCode())
                .isEqualTo(403);
        assertThat(call("PUT", productPath, gatewaySecret, BRANCH, "{\"priceOverride\":12.5}", owner).statusCode())
                .isEqualTo(400);
        var update = call("PUT", productPath, gatewaySecret, BRANCH, "{\"priceOverride\":55000}", owner);
        assertThat(update.statusCode()).isEqualTo(200);
        assertThat(stored(update.body()).at("/data/variants/0/effectivePrice").asInt()).isEqualTo(55000);
        String history = "/api/v1/products/owner-activity?actor=" + owner[3] + "&action=BRANCH_PRICE";
        var events = call("GET", history, gatewaySecret, BRANCH, null, owner);
        assertThat(events.statusCode()).isEqualTo(200);
        var items = stored(events.body()).at("/data/entries");
        String range = "&from=" + stored(events.body()).at("/data/fromInclusive").asText()
                + "&to=" + stored(events.body()).at("/data/toExclusive").asText();
        var export = call("GET", history + range, gatewaySecret, BRANCH, null, owner);
        assertThat(export.statusCode()).isEqualTo(200);
        assertThat(stored(export.body()).at("/data/entries")).isEqualTo(items);
        assertThat(items.size()).isEqualTo(1);
        assertThat(items.get(0).path("actorId").asText()).isEqualTo(owner[3]);
        assertThat(items.get(0).path("resourceId").asText()).isEqualTo(product.toString());
        assertThat(items.get(0).path("afterValue").asText()).isEqualTo("55000");
        assertThat(call("GET", history, gatewaySecret, BRANCH, null, cashier).statusCode()).isEqualTo(403);
        var isolated = call("GET", history, gatewaySecret, OTHER_BRANCH, null, owner);
        assertThat(isolated.statusCode()).isEqualTo(200);
        assertThat(stored(isolated.body()).at("/data/entries").isArray()).isTrue();
        assertThat(stored(isolated.body()).at("/data/entries").size()).isZero();
        var tenantRequest = HttpRequest.newBuilder(URI.create("http://localhost:" + port + history))
                .header("X-Tenant-Id", UUID.randomUUID().toString())
                .header("X-Branch-Id", BRANCH.toString())
                .header("X-Internal-Secret", gatewaySecret)
                .headers(owner).GET().build();
        var otherTenant = http.send(tenantRequest, HttpResponse.BodyHandlers.ofString());
        assertThat(otherTenant.statusCode()).isEqualTo(200);
        assertThat(stored(otherTenant.body()).at("/data/entries").isArray()).isTrue();
        assertThat(stored(otherTenant.body()).at("/data/entries").size()).isZero();

        var pos = call("GET", "/api/v1/products?isTopping=false&branchId=" + BRANCH,
                gatewaySecret, BRANCH, null, cashier);
        assertThat(pos.statusCode()).isEqualTo(200);
        assertThat(stored(pos.body()).path("data").valueStream().filter(row -> row.path("id").asText()
                .equals(product.toString())).findFirst().orElseThrow().at("/variants/0/basePrice").asInt()).isEqualTo(55000);
        assertThat(call("GET", "/api/v1/products?branchId=" + OTHER_BRANCH, gatewaySecret, BRANCH, null, cashier)
                .statusCode()).isEqualTo(403);

        var sale = stored(assertQuote(quoteInput(option), 200).body()).path("data");
        assertThat(sale.path("unitPriceSnapshot").asInt()).isEqualTo(55000);
        assertThat(sale.at("/options/0/priceDeltaSnapshot").asInt()).isEqualTo(5000);
        var other = call("POST", QUOTE_PATH, quoteSecret, OTHER_BRANCH, quoteInput(option).toString(),
                "Content-Type", "application/json");
        assertThat(other.statusCode()).isEqualTo(200);
        assertThat(stored(other.body()).at("/data/unitPriceSnapshot").asInt()).isEqualTo(45000);

        assertThat(call("PUT", productPath, gatewaySecret, BRANCH,
                "{\"available\":false,\"priceOverride\":55000}", owner).statusCode()).isEqualTo(200);
        var options = call("GET", "/api/v1/products/" + product + "/pos-options", gatewaySecret, BRANCH, null, cashier);
        assertThat(options.statusCode()).isEqualTo(200);
        assertThat(stored(options.body()).at("/data/available").asBoolean()).isFalse();
        assertQuote(quoteInput(option), 400);
        assertThat(call("DELETE", productPath, gatewaySecret, BRANCH, null, owner).statusCode()).isEqualTo(204);
        assertThat(stored(assertQuote(quoteInput(option), 200).body()).at("/data/unitPriceSnapshot").asInt()).isEqualTo(45000);
    }

    /** Observes actual Hibernate statements, including the HTTP server thread. */
    public static class OwnerQuerySqlInspector implements StatementInspector {
        private static volatile boolean capturing;
        private static volatile boolean quoteCapturing;
        private static volatile Runnable quoteBeforeItems;
        private static final List<String> quoteObservations = new CopyOnWriteArrayList<>();
        private static final List<Boolean> observations = new CopyOnWriteArrayList<>();

        @Override
        public String inspect(String sql) {
            if (quoteCapturing) {
                String state =
                        db.queryForObject(
                                "select"
                                    + " current_setting('transaction_isolation')||':'||current_setting('transaction_read_only')",
                                String.class);
                quoteObservations.add(
                        state
                                + ":"
                                + TransactionSynchronizationManager.isActualTransactionActive()
                                + ":"
                                + TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            }
            var hook = quoteBeforeItems;
            if (hook != null && sql.contains("option_items")) {
                quoteBeforeItems = null;
                hook.run();
            }
            if (capturing) {
                observations.add(
                        TransactionSynchronizationManager.isActualTransactionActive()
                                && TransactionSynchronizationManager
                                        .isCurrentTransactionReadOnly());
            }
            return sql;
        }
    }

    private HttpResponse<String> ownerQuery(UUID tenant, String type, UUID id, String credential)
            throws Exception {
        var request =
                HttpRequest.newBuilder(
                                URI.create(
                                        "http://localhost:"
                                                + port
                                                + "/api/v1/products/recipe-owners/"
                                                + type
                                                + "/"
                                                + id))
                        .header("X-Tenant-Id", tenant.toString())
                        .header("X-User-Id", RECIPE_PRINCIPAL.toString());
        if (credential != null) {
            request.header("X-Internal-Secret", credential);
        }
        return http.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private Map<String, String> ownerQueryDatabaseSnapshot() {
        var result = new LinkedHashMap<String, String>();
        for (String table :
                List.of(
                        "categories",
                        "products",
                        "product_variants",
                        "option_groups",
                        "option_items",
                        "product_option_groups",
                        "catalog_evidence_requests",
                        "catalog_owner_evidence",
                        "catalog_evidence_claims",
                        "catalog_evidence_audit")) {
            result.put(
                    table,
                    root.queryForObject(
                            "select coalesce(jsonb_agg(j order by j::text)::text,'[]') "
                                    + "from (select to_jsonb(t) j from "
                                    + schema
                                    + "."
                                    + table
                                    + " t) snapshot",
                            String.class));
        }
        return result;
    }

    @Test
    void ownerQueryMaterializesReadOnlyGraphWithoutOsivAndDoesNotWrite() throws Exception {
        var before = ownerQueryDatabaseSnapshot();
        OwnerQuerySqlInspector.observations.clear();
        OwnerQuerySqlInspector.capturing = true;
        HttpResponse<String> response;
        try {
            response = ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret);
        } finally {
            OwnerQuerySqlInspector.capturing = false;
        }
        assertThat(response.statusCode()).isEqualTo(200);
        var result = stored(response.body()).path("data");
        assertThat(result.path("ownerId").asText()).isEqualTo(variant.toString());
        assertThat(result.path("productId").asText()).isEqualTo(product.toString());
        assertThat(result.path("active").asBoolean()).isTrue();
        assertThat(result.path("allowedOptionItemIds").get(0).asText())
                .isEqualTo(option.toString());
        assertThat(result.at("/optionGroups/0/options/0/optionItemId").asText())
                .isEqualTo(option.toString());
        assertThat(OwnerQuerySqlInspector.observations).isNotEmpty().containsOnly(true);
        System.out.println(
                "AR14 ownerQuery SQL statements=" + OwnerQuerySqlInspector.observations.size());
        assertThat(ownerQueryDatabaseSnapshot()).isEqualTo(before);
        assertThat(ownerQuery(TENANT, "OPTION_ITEM", option, gatewaySecret).statusCode())
                .isEqualTo(200);
        assertThat(ownerQueryDatabaseSnapshot()).isEqualTo(before);
    }

    @Test
    void ownerQueryRejectsCredentialsMissingAndForeignIdentitiesWithoutWrites() throws Exception {
        var before = ownerQueryDatabaseSnapshot();
        assertThat(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, null).statusCode())
                .isEqualTo(401);
        assertThat(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, "invalid-qa-only").statusCode())
                .isEqualTo(401);
        assertThat(
                        ownerQuery(UUID.randomUUID(), "PRODUCT_VARIANT", variant, gatewaySecret)
                                .statusCode())
                .isEqualTo(404);
        assertThat(ownerQuery(UUID.randomUUID(), "OPTION_ITEM", option, gatewaySecret).statusCode())
                .isEqualTo(404);
        assertThat(
                        ownerQuery(TENANT, "PRODUCT_VARIANT", UUID.randomUUID(), gatewaySecret)
                                .statusCode())
                .isEqualTo(404);
        assertThat(ownerQuery(TENANT, "UNKNOWN", variant, gatewaySecret).statusCode())
                .isEqualTo(400);
        assertThat(ownerQueryDatabaseSnapshot()).isEqualTo(before);
        // A rejected/foreign call must not contaminate the next authenticated request.
        assertThat(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret).statusCode())
                .isEqualTo(200);
    }

    @Test
    void ownerQueryPreservesLinkedActiveSelectionMetadataAndToppingSemantics() throws Exception {
        UUID hidden = UUID.randomUUID(), plain = UUID.randomUUID();
        root.update(
                "insert into "
                        + schema
                        + ".option_items(id,tenant_id,option_group_id,item_code,item_name,is_active)"
                        + " values(?,?,?,?,?,false)",
                hidden,
                TENANT,
                group,
                hidden.toString().substring(0, 20),
                "hidden");
        root.update(
                "insert into "
                        + schema
                        + ".option_items(id,tenant_id,option_group_id,item_code,item_name)"
                        + " values(?,?,?,?,?)",
                plain,
                TENANT,
                group,
                plain.toString().substring(0, 20),
                "display");
        root.update(
                "update "
                        + schema
                        + ".option_groups set"
                        + " selection_type='MULTI',min_select=1,max_select=3,is_required=true where"
                        + " id=?",
                group);
        var data =
                stored(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret).body())
                        .path("data");
        assertThat(data.path("allowedOptionItemIds").size()).isEqualTo(1);
        assertThat(data.at("/optionGroups/0/options").size()).isEqualTo(2);
        assertThat(data.at("/optionGroups/0/selectionType").asText()).isEqualTo("MULTI");
        assertThat(data.at("/optionGroups/0/minSelect").asInt()).isEqualTo(1);
        assertThat(data.at("/optionGroups/0/maxSelect").asInt()).isEqualTo(3);
        assertThat(data.at("/optionGroups/0/required").asBoolean()).isTrue();
        assertThat(ownerQuery(TENANT, "OPTION_ITEM", plain, gatewaySecret).statusCode())
                .isEqualTo(404);
        var topping =
                stored(ownerQuery(TENANT, "OPTION_ITEM", option, gatewaySecret).body())
                        .path("data");
        assertThat(topping.path("productId").isNull()).isTrue();
        assertThat(topping.path("optionGroups").isEmpty()).isTrue();
        root.update("update " + schema + ".option_groups set is_active=false where id=?", group);
        var variantWithoutInactiveGroup =
                ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret);
        assertThat(variantWithoutInactiveGroup.statusCode()).isEqualTo(200);
        assertThat(stored(variantWithoutInactiveGroup.body()).at("/data/optionGroups").isEmpty())
                .isTrue();
        assertThat(
                        stored(ownerQuery(TENANT, "OPTION_ITEM", option, gatewaySecret).body())
                                .at("/data/active")
                                .asBoolean())
                .isFalse();
    }

    @Test
    void ownerQueryPreservesExistingStatusPredicateWithoutApprovingQuotePolicy() throws Exception {
        // Characterize this endpoint only: OUT_OF_STOCK != INACTIVE is existing legacy behavior.
        root.update("update " + schema + ".products set status='OUT_OF_STOCK' where id=?", product);
        assertThat(
                        stored(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret).body())
                                .at("/data/active")
                                .asBoolean())
                .isTrue();
        root.update("update " + schema + ".products set status='INACTIVE' where id=?", product);
        assertThat(
                        stored(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret).body())
                                .at("/data/active")
                                .asBoolean())
                .isFalse();
        root.update("update " + schema + ".products set status='ACTIVE' where id=?", product);
        root.update(
                "update " + schema + ".product_variants set is_active=false where id=?", variant);
        assertThat(
                        stored(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret).body())
                                .at("/data/active")
                                .asBoolean())
                .isFalse();
    }

    @Test
    void ownerQueryRejectsForeignRelatedProductAndGroup() throws Exception {
        root.update(
                "update " + schema + ".products set tenant_id=? where id=?",
                UUID.randomUUID(),
                product);
        assertThat(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret).statusCode())
                .isEqualTo(404);
        root.update("update " + schema + ".products set tenant_id=? where id=?", TENANT, product);
        root.update(
                "update " + schema + ".option_groups set tenant_id=? where id=?",
                UUID.randomUUID(),
                group);
        var variantWithoutForeignGroup =
                ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret);
        assertThat(variantWithoutForeignGroup.statusCode()).isEqualTo(200);
        assertThat(stored(variantWithoutForeignGroup.body()).at("/data/optionGroups").isEmpty())
                .isTrue();
        assertThat(ownerQuery(TENANT, "OPTION_ITEM", option, gatewaySecret).statusCode())
                .isEqualTo(404);
    }
}
