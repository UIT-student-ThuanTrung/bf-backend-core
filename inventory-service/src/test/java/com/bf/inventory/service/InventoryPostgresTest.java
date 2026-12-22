package com.bf.inventory.service;

import java.util.Map;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.inventory.InventoryServiceApplication;
import com.bf.inventory.api.InventoryException;
import com.bf.inventory.api.InventoryModels.CreateIngredient;
import com.bf.inventory.api.InventoryModels.Ingredient;
import com.bf.inventory.api.InventoryModels.Opening;
import com.bf.inventory.api.InventoryModels.PatchIngredient;
import com.bf.inventory.api.InventoryModels.Receipt;
import com.bf.inventory.api.InventoryModels.Unit;
import com.bf.inventory.api.PurchaseModels;
import com.bf.inventory.consumption.ConsumptionEffectPlanner;
import com.bf.inventory.policy.QuantityPolicyModels;
import com.bf.inventory.policy.QuantityPolicyService;
import com.bf.inventory.production.ProductionModels;
import com.bf.inventory.production.ProductionService;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.repository.PurchaseRepository;
import com.bf.inventory.repository.StockQueryRepository;
import com.bf.inventory.production.ExpiryModels;
import com.bf.inventory.security.InventoryIdentity;
import com.bf.inventory.stocktake.StocktakeModels;
import com.bf.inventory.stocktake.StocktakeService;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.zip.ZipInputStream;
import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Stream;

/** Only a disposable, explicitly named test database is accepted. No production defaults. */
@EnabledIfEnvironmentVariable(
        named = "INVENTORY_TEST_JDBC_URL",
        matches = ".*[/]inventory_us40_test([?].*)?")
class InventoryPostgresTest {
    static HikariDataSource admin, runtime;
    static JdbcTemplate jdbc, adminJdbc;
    static TransactionTemplate tx;
    static InventoryService service;
    static String schema, role;
    InventoryIdentity owner =
            new InventoryIdentity(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "OWNER");

    @BeforeAll
    static void start() {
        String url = System.getenv("INVENTORY_TEST_JDBC_URL");
        String user = System.getenv("INVENTORY_TEST_DB_USER"),
                password = System.getenv("INVENTORY_TEST_DB_PASSWORD");
        var config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(user);
        config.setPassword(password);
        admin = new HikariDataSource(config);
        adminJdbc = new JdbcTemplate(admin);
        String suffix = UUID.randomUUID().toString().replace("-", "");
        schema = "inv_test_" + suffix;
        role = "inv_role_" + suffix;
        Flyway.configure()
                .dataSource(admin)
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/migration")
                .load()
                .migrate();
        String runtimePassword = UUID.randomUUID().toString().replace("-", "");
        adminJdbc.execute(
                "CREATE ROLE "
                        + role
                        + " LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE NOINHERIT PASSWORD '"
                        + runtimePassword
                        + "'");
        adminJdbc.execute("GRANT USAGE ON SCHEMA " + schema + " TO " + role);
        adminJdbc.execute(
                "GRANT SELECT,INSERT,UPDATE ON ALL TABLES IN SCHEMA " + schema + " TO " + role);
        adminJdbc.execute(
                "GRANT DELETE ON "
                        + schema
                        + ".purchase_receipt_lines,"
                        + schema
                        + ".inventory_last_purchase_prices TO "
                        + role);
        adminJdbc.execute(
                "GRANT USAGE,SELECT ON ALL SEQUENCES IN SCHEMA " + schema + " TO " + role);
        // Connect directly as the non-owner login: RESET ROLE must not recover
        // bootstrap administrator privileges on any pooled runtime connection.
        var r = new HikariConfig();
        r.setJdbcUrl(url);
        r.setUsername(role);
        r.setPassword(runtimePassword);
        r.setMaximumPoolSize(4);
        r.setSchema(schema);
        runtime = new HikariDataSource(r);
        jdbc = new JdbcTemplate(runtime);
        tx = new TransactionTemplate(new DataSourceTransactionManager(runtime));
        service = new InventoryService(new InventoryRepository(jdbc));
        assertThat(
                        jdbc.queryForObject(
                                "select rolbypassrls or rolsuper from pg_roles where rolname=current_user",
                                Boolean.class))
                .isFalse();
        assertThat(jdbc.queryForObject("select session_user::text", String.class)).isEqualTo(role);
        assertThat(jdbc.queryForObject("select current_user::text", String.class)).isEqualTo(role);
        assertThat(
                        jdbc.queryForObject(
                                "select nspowner=(select oid from pg_roles where rolname=current_user) from pg_namespace where nspname=?",
                                Boolean.class,
                                schema))
                .isFalse();
        jdbc.execute("RESET ROLE");
        assertThat(jdbc.queryForObject("select current_user::text", String.class)).isEqualTo(role);
    }

    @AfterAll
    static void stop() {
        if (runtime != null) {
            runtime.close();
        }
        if (admin != null) {
            if (schema != null) {
                adminJdbc.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
            if (role != null) {
                adminJdbc.execute("DROP ROLE IF EXISTS " + role);
            }
            admin.close();
        }
    }

    Ingredient create() {
        return tx.execute(
                s ->
                        service.create(
                                owner,
                                new CreateIngredient(
                                        "TEA_" + UUID.randomUUID().toString().replace("-", ""),
                                        "Tea " + UUID.randomUUID(),
                                        "g",
                                        null,
                                        null,
                                        BigDecimal.ZERO,
                                        List.of(new Unit("kg", new BigDecimal("1000"))),
                                        false)));
    }

    ProductionService production() {
        return new ProductionService(new InventoryRepository(jdbc));
    }

    Ingredient semi() {
        return tx.execute(
                s ->
                        service.create(
                                owner,
                                new CreateIngredient(
                                        "SEMI_" + UUID.randomUUID().toString().replace("-", ""),
                                        "Prepared " + UUID.randomUUID(),
                                        "ml",
                                        null,
                                        null,
                                        BigDecimal.ZERO,
                                        List.of(),
                                        false,
                                        "SEMI_FINISHED",
                                        120)));
    }

    ProductionModels.Batch draft(Ingredient raw, Ingredient output) {
        UUID recipe = UUID.randomUUID();
        var snapshot =
                new ProductionModels.RecipeSnapshot(
                        recipe,
                        output.ingredientId(),
                        1,
                        new BigDecimal("1000"),
                        "ml",
                        List.of(
                                new ProductionModels.Component(
                                        raw.ingredientId(),
                                        new BigDecimal("100"),
                                        raw.baseUnit())));
        return tx.execute(
                s ->
                        production()
                                .create(
                                        owner,
                                        new ProductionModels.DraftInput(
                                                UUID.randomUUID(), recipe, new BigDecimal("1000")),
                                        snapshot));
    }

    ProductionModels.ConfirmInput productionInput(
            Ingredient input, String output, Instant at, int expiryMinutes, String loss) {
        return new ProductionModels.ConfirmInput(
                UUID.randomUUID(),
                new BigDecimal(output),
                at,
                at.plusSeconds(expiryMinutes * 60L),
                List.of(
                        new ProductionModels.ActualInput(
                                input.ingredientId(), new BigDecimal("100"), input.baseUnit())),
                new BigDecimal(loss),
                "Actual batch completion");
    }

    ProductionModels.Document post(ProductionModels.Batch b, ProductionModels.ConfirmInput input) {
        return tx.execute(
                s -> production().confirm(owner, b.batchId(), ProductionService.etag(b), input));
    }

    ProductionModels.Document sale(Ingredient output, String quantity, Instant at) {
        var who =
                new InventoryIdentity(owner.tenantId(), owner.branchId(), owner.userId(), "ORDER");
        var request =
                new ProductionModels.Consumption(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        BigDecimal.ONE,
                        at,
                        List.of(),
                        ProductionModels.Trigger.DONE);
        return tx.execute(
                s ->
                        production()
                                .consume(
                                        who,
                                        request,
                                        new ProductionModels.ConsumptionSnapshot(
                                                "{\"recipeSnapshot\":true}",
                                                List.of(
                                                        new ProductionModels.Component(
                                                                output.ingredientId(),
                                                                new BigDecimal(quantity),
                                                                output.baseUnit())))));
    }

    BigDecimal balance(Ingredient i) {
        return tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    return jdbc.queryForObject(
                            "select coalesce((select quantity from stock_balances where tenant_id=? and branch_id=? and "
                                    + "ingredient_id=?),0)",
                            BigDecimal.class,
                            owner.tenantId(),
                            owner.branchId(),
                            i.ingredientId());
                });
    }

    void opening(Ingredient raw) {
        tx.execute(
                s ->
                        service.opening(
                                owner,
                                raw.ingredientId(),
                                new Opening(
                                        UUID.randomUUID(),
                                        new BigDecimal("1000"),
                                        new BigDecimal("2"))));
    }

    StocktakeService stocktakes() {
        return new StocktakeService(
                new InventoryRepository(jdbc),
                owner.tenantId() + "/" + owner.branchId(),
                "test-cutover-reviewed");
    }

    StocktakeModels.Stocktake stocktake() {
        return tx.execute(
                s ->
                        stocktakes()
                                .create(
                                        owner,
                                        UUID.randomUUID(),
                                        new StocktakeModels.Create(
                                                StocktakeModels.Scope.ALL, null)));
    }

    @Test
    void legacyStocktakeRetryRestoresScopeWithoutReloadingHistoricalResult() {
        create();
        UUID key = UUID.randomUUID(), legacyKey = UUID.randomUUID();
        var input = new StocktakeModels.Create(StocktakeModels.Scope.ALL, null);
        var first = tx.execute(s -> stocktakes().create(owner, key, input));
        count(first, first.details().getFirst().ingredientId(), "0");
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    // Seed the shape written before this change without modifying immutable
                    // history.
                    jdbc.update(
                            "insert into inventory_stocktake_operations(tenant_id,branch_id,operation_key,action,"
                                    + "fingerprint,response) select tenant_id,branch_id,?,action,fingerprint,"
                                    + "(response::jsonb-'tenantId')::text from inventory_stocktake_operations where tenant_id=? "
                                    + "and branch_id=? and operation_key=?",
                            legacyKey,
                            owner.tenantId(),
                            owner.branchId(),
                            key);
                    return null;
                });
        var replay = tx.execute(s -> stocktakes().create(owner, legacyKey, input));
        assertThat(replay).isEqualTo(first);
        assertThat(replay.tenantId()).isEqualTo(owner.tenantId());
        assertThat(replay.branchId()).isEqualTo(owner.branchId());
        assertThat(replay.details().getFirst().countedQty()).isNull();
    }

    @Test
    void purchaseAndProductionResponsesRetainTheirDatabaseScope() {
        var raw = create();
        var out = semi();
        opening(raw);
        var p = purchases();
        var draft =
                tx.execute(
                        s ->
                                p.create(
                                        owner,
                                        UUID.randomUUID(),
                                        input(raw.ingredientId(), "1", "2", "PAID", null)));
        var detail = tx.execute(s -> p.get(owner, draft.receiptId()));
        var summary = tx.execute(s -> p.list(owner, null, 0, 20)).content().getFirst();
        assertThat(detail.tenantId()).isEqualTo(owner.tenantId());
        assertThat(detail.branchId()).isEqualTo(owner.branchId());
        assertThat(summary.tenantId()).isEqualTo(owner.tenantId());
        assertThat(summary.branchId()).isEqualTo(owner.branchId());
        var batch = draft(raw, out);
        var document =
                post(batch, productionInput(raw, "1000", Instant.now().minusSeconds(1), 60, "0"));
        var lot = tx.execute(s -> production().lots(owner, out.ingredientId())).getFirst();
        assertThat(batch.tenantId()).isEqualTo(owner.tenantId());
        assertThat(batch.branchId()).isEqualTo(owner.branchId());
        assertThat(document.tenantId()).isEqualTo(owner.tenantId());
        assertThat(document.branchId()).isEqualTo(owner.branchId());
        assertThat(lot.tenantId()).isEqualTo(owner.tenantId());
        assertThat(lot.branchId()).isEqualTo(owner.branchId());
    }

    StocktakeModels.Stocktake count(StocktakeModels.Stocktake st, UUID ingredient, String amount) {
        var d =
                st.details().stream()
                        .filter(x -> x.ingredientId().equals(ingredient))
                        .findFirst()
                        .orElseThrow();
        var part =
                new StocktakeModels.CountPart(
                        "shelf",
                        new BigDecimal(amount),
                        d.baseUnit(),
                        Instant.now(),
                        BigDecimal.ZERO,
                        "physical-count-reviewed");
        return tx.execute(
                s ->
                        stocktakes()
                                .count(
                                        owner,
                                        st.stocktakeId(),
                                        d.detailId(),
                                        StocktakeService.etag(st),
                                        new StocktakeModels.Count(
                                                List.of(part),
                                                StocktakeModels.Reason.COUNT_ERROR)));
    }

    StocktakeModels.Stocktake submit(StocktakeModels.Stocktake st) {
        return tx.execute(
                s ->
                        stocktakes()
                                .transition(
                                        owner,
                                        st.stocktakeId(),
                                        StocktakeService.etag(st),
                                        UUID.randomUUID(),
                                        "SUBMIT",
                                        new StocktakeModels.Action("Count complete")));
    }

    StocktakeModels.Review review(StocktakeModels.Stocktake st) {
        return tx.execute(
                s ->
                        stocktakes()
                                .review(
                                        owner,
                                        st.stocktakeId(),
                                        StocktakeModels.ReviewInput.defaults()));
    }

    @Test
    void rawStocktakePreservesPostSnapshotActivityAndApproveRetryIsExactlyOnce() {
        var raw = create();
        opening(raw);
        var initial = stocktake();
        var counted = count(initial, raw.ingredientId(), "995");
        // A local stock writer after S must survive the count adjustment.
        var output = semi();
        var b = draft(raw, output);
        post(b, productionInput(raw, "1000", Instant.now(), 60, "0"));
        var submitted = submit(counted);
        var quote = review(submitted);
        UUID key = UUID.randomUUID();
        var input =
                new StocktakeModels.Approve(
                        quote.fingerprint(),
                        "No unresolved physical changes",
                        StocktakeModels.ReviewInput.defaults());
        var done =
                tx.execute(
                        s ->
                                stocktakes()
                                        .approve(
                                                owner,
                                                submitted.stocktakeId(),
                                                StocktakeService.etag(submitted),
                                                key,
                                                input));
        assertThat(done.status()).isEqualTo("APPROVED");
        assertThat(balance(raw)).isEqualByComparingTo("895");
        assertThat(
                        tx.<StocktakeModels.Stocktake>execute(
                                s ->
                                        stocktakes()
                                                .approve(
                                                        owner,
                                                        submitted.stocktakeId(),
                                                        "stale",
                                                        key,
                                                        input)))
                .isEqualTo(done);
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from stock_movements where reason='STOCKTAKE_ADJUST'",
                                            Long.class))
                            .isEqualTo(1);
                    return null;
                });
    }

    @Test
    void stocktakePreservesReceiptAndRejectsUncertifiedLateSaleBeforeAndAfterApproval() {
        var raw = create();
        opening(raw);
        var order = new InventoryIdentity(owner.tenantId(), owner.branchId(), owner.userId(), "ORDER");
        var snapshot = new ProductionModels.ConsumptionSnapshot(
                "{\"recipeSnapshot\":true}",
                List.of(new ProductionModels.Component(raw.ingredientId(), BigDecimal.ONE, raw.baseUnit())));
        var late = new ProductionModels.Consumption(UUID.randomUUID(), UUID.randomUUID(), BigDecimal.ONE,
                Instant.now(), List.of(), ProductionModels.Trigger.DONE);
        var submitted = submit(count(stocktake(), raw.ingredientId(), "995"));
        var first = review(submitted);
        var purchase = purchases();
        var receipt = tx.execute(s -> purchase.create(owner, UUID.randomUUID(),
                input(raw.ingredientId(), "10", "2", "PAID", null)));
        confirm(purchase, receipt, false);
        assertCutoverConflict("LEGACY_SOURCE_UNCERTIFIED", order, late, snapshot);
        assertThat(balance(raw)).isEqualByComparingTo("1010");

        var manager = new InventoryIdentity(owner.tenantId(), owner.branchId(), UUID.randomUUID(), "MANAGER");
        var id = submitted.stocktakeId();
        var etag = StocktakeService.etag(submitted);
        var valuation = StocktakeModels.ReviewInput.defaults();
        var stale = new StocktakeModels.Approve(first.fingerprint(), "QA physical review", valuation);
        assertThatThrownBy(() -> tx.execute(s -> stocktakes().approve(manager, id, etag, UUID.randomUUID(), stale)))
                .isInstanceOfSatisfying(InventoryException.class,
                        error -> assertThat(error.errorCode()).isEqualTo("CHECKPOINT_INVALIDATED"));
        var updated = tx.execute(s -> stocktakes().review(manager, id, valuation));
        var line = updated.lines().getFirst();
        assertThat(line.systemQty()).isEqualByComparingTo("1000");
        assertThat(line.changesSinceSnapshot()).isEqualByComparingTo("10");
        assertThat(line.projectedQty()).isEqualByComparingTo("1005");
        var approval = new StocktakeModels.Approve(updated.fingerprint(), "QA receipt reconciled", valuation);
        var key = UUID.randomUUID();
        var posted = tx.execute(s -> stocktakes().approve(manager, id, etag, key, approval));
        assertThat(posted.approvedBy()).isEqualTo(manager.userId());
        assertCutoverConflict("LEGACY_SOURCE_UNCERTIFIED", order, late, snapshot);
        assertThat(balance(raw)).isEqualByComparingTo("1005");
        var replay = tx.execute(s -> stocktakes().approve(manager, id, etag, key, approval));
        assertThat(replay).isEqualTo(posted);
    }

    @Test
    void stocktakeMissingCountDiffersFromZeroAndOverlapsAreRejected() {
        var raw = create();
        var st = stocktake();
        assertThat(st.details().getFirst().countedQty()).isNull();
        assertThatThrownBy(() -> submit(st)).hasMessageContaining("All details");
        assertThatThrownBy(this::stocktake).hasMessageContaining("active stocktake");
        var counted = count(st, raw.ingredientId(), "0");
        var submitted = submit(counted);
        var quote = review(submitted);
        var done =
                tx.execute(
                        s ->
                                stocktakes()
                                        .approve(
                                                owner,
                                                submitted.stocktakeId(),
                                                StocktakeService.etag(submitted),
                                                UUID.randomUUID(),
                                                new StocktakeModels.Approve(
                                                        quote.fingerprint(),
                                                        "Zero physically confirmed",
                                                        StocktakeModels.ReviewInput.defaults())));
        assertThat(done.status()).isEqualTo("APPROVED");
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from stock_movements", Long.class))
                            .isZero();
                    return null;
                });
    }

    @Test
    void recountKeepsPriorSnapshotAndClearsCounts() {
        var raw = create();
        opening(raw);
        var first = count(stocktake(), raw.ingredientId(), "990");
        var next =
                tx.execute(
                        s ->
                                stocktakes()
                                        .transition(
                                                owner,
                                                first.stocktakeId(),
                                                StocktakeService.etag(first),
                                                UUID.randomUUID(),
                                                "RECOUNT",
                                                new StocktakeModels.Action("Recount shelf")));
        assertThat(next.roundId()).isNotEqualTo(first.roundId());
        assertThat(next.details().getFirst().countedQty()).isNull();
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select counted_qty from inventory_stocktake_details where round_id=?",
                                            BigDecimal.class,
                                            first.roundId()))
                            .isEqualByComparingTo("990");
                    assertThatThrownBy(
                                    () ->
                                            jdbc.update(
                                                    "update inventory_stocktake_details set counted_qty=1 where round_id=?",
                                                    first.roundId()))
                            .isInstanceOf(DataAccessException.class);
                    s.setRollbackOnly();
                    return null;
                });
    }

    @Test
    void stocktakeBlocksUnknownValuationAndRollsBackAllLines() {
        // Force the valued line to post first so the failure proves rollback
        // of already-written stock, revision and history, not just preflight.
        var pair =
                Stream.of(create(), create())
                        .sorted(Comparator.comparing(i -> i.ingredientId().toString()))
                        .toList();
        var raw = pair.getFirst();
        var unknown = pair.getLast();
        opening(raw);
        var st = count(stocktake(), raw.ingredientId(), "995");
        st = count(st, unknown.ingredientId(), "1");
        var submitted = submit(st);
        var quote = review(submitted);
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                stocktakes()
                                                        .approve(
                                                                owner,
                                                                submitted.stocktakeId(),
                                                                StocktakeService.etag(submitted),
                                                                UUID.randomUUID(),
                                                                new StocktakeModels.Approve(
                                                                        quote.fingerprint(),
                                                                        "Confirmed",
                                                                        StocktakeModels.ReviewInput
                                                                                .defaults()))))
                .hasMessageContaining("known posting cost");
        assertThat(balance(raw)).isEqualByComparingTo("1000");
        assertThat(balance(unknown)).isEqualByComparingTo("0");
        assertThat(tx.execute(s -> stocktakes().get(owner, submitted.stocktakeId())).status())
                .isEqualTo("SUBMITTED");
        tx.execute(
                s -> {
                    var r = new InventoryRepository(jdbc);
                    r.scope(owner);
                    assertThat(r.localRevision(owner)).isEqualTo(quote.currentRevision());
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from inventory_stocktake_adjustments",
                                            Long.class))
                            .isZero();
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from stock_movements where reason='STOCKTAKE_ADJUST'",
                                            Long.class))
                            .isZero();
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from inventory_stocktake_audit where action='APPROVE'",
                                            Long.class))
                            .isZero();
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from inventory_stocktake_operations where action='APPROVE'",
                                            Long.class))
                            .isZero();
                    return null;
                });
    }

    @Test
    void participatingManagerCannotSelfApproveButOwnerCan() {
        var raw = create();
        opening(raw);
        var st = stocktake();
        var manager =
                new InventoryIdentity(
                        owner.tenantId(), owner.branchId(), UUID.randomUUID(), "MANAGER");
        var d = st.details().getFirst();
        var p =
                new StocktakeModels.CountPart(
                        "shelf",
                        new BigDecimal("990"),
                        "g",
                        Instant.now(),
                        BigDecimal.ZERO,
                        "Confirmed");
        var counted =
                tx.execute(
                        s ->
                                stocktakes()
                                        .count(
                                                manager,
                                                st.stocktakeId(),
                                                d.detailId(),
                                                StocktakeService.etag(st),
                                                new StocktakeModels.Count(
                                                        List.of(p),
                                                        StocktakeModels.Reason.COUNT_ERROR)));
        var submitted = submit(counted);
        var quote =
                tx.execute(
                        s ->
                                stocktakes()
                                        .review(
                                                manager,
                                                submitted.stocktakeId(),
                                                StocktakeModels.ReviewInput.defaults()));
        var input =
                new StocktakeModels.Approve(
                        quote.fingerprint(), "Confirmed", StocktakeModels.ReviewInput.defaults());
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                stocktakes()
                                                        .approve(
                                                                manager,
                                                                submitted.stocktakeId(),
                                                                StocktakeService.etag(submitted),
                                                                UUID.randomUUID(),
                                                                input)))
                .hasMessageContaining("participating manager");
        assertThat(
                        tx.execute(
                                        s ->
                                                stocktakes()
                                                        .approve(
                                                                owner,
                                                                submitted.stocktakeId(),
                                                                StocktakeService.etag(submitted),
                                                                UUID.randomUUID(),
                                                                input))
                                .status())
                .isEqualTo("APPROVED");
    }

    @Test
    void cancellationWasteChargesOnlyActualsAndReferencesConsumedPartsOnce() {
        var raw = create();
        opening(raw);
        var order =
                new InventoryIdentity(owner.tenantId(), owner.branchId(), owner.userId(), "ORDER");
        var request =
                new ProductionModels.Consumption(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        BigDecimal.ONE,
                        Instant.now(),
                        List.of(),
                        ProductionModels.Trigger.DONE);
        var snapshot =
                new ProductionModels.ConsumptionSnapshot(
                        "{\"recipeSnapshot\":true}",
                        List.of(
                                new ProductionModels.Component(
                                        raw.ingredientId(), BigDecimal.ONE, raw.baseUnit())));
        var reviewer = UUID.randomUUID();
        var actual = new ProductionModels.CancellationWaste(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), reviewer, "INPUT_ERROR", false,
                List.of(new ProductionModels.UsedIngredient(raw.ingredientId(), new BigDecimal("2.500"))));
        var done = new ProductionModels.CancellationWaste(request.sourcePartId(), actual.orderId(),
                actual.orderItemId(), reviewer, "INPUT_ERROR", true, List.of());
        assertThatThrownBy(() -> tx.execute(s -> production().cancellationWaste(owner, actual)))
                .hasMessageContaining("Approved Order");
        assertThatThrownBy(() -> tx.execute(s -> production().cancellationWaste(order, done)))
                .hasMessageContaining("reference mismatch");
        var doc = tx.execute(s -> production().cancellationWaste(order, actual));
        var replay = tx.execute(s -> production().cancellationWaste(order, actual));
        assertThat(replay).isEqualTo(doc);
        assertThat(balance(raw)).isEqualByComparingTo("997.5");
        var late = new ProductionModels.Consumption(actual.sourcePartId(), request.variantId(), BigDecimal.ONE,
                request.occurredAt(), List.of(), ProductionModels.Trigger.DONE);
        assertThatThrownBy(() -> tx.execute(s -> production().consume(order, late, snapshot)))
                .hasMessageContaining("already recorded as waste");
        tx.execute(s -> production().consume(order, request, snapshot));
        var reference = tx.execute(s -> production().cancellationWaste(order, done));
        var repeated = tx.execute(s -> production().cancellationWaste(order, done));
        assertThat(repeated).isEqualTo(reference);
        assertThat(balance(raw)).isEqualByComparingTo("996.5");
        var refund = new ProductionModels.RefundWaste(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID());
        assertThatThrownBy(() -> tx.execute(s -> production().refundWaste(order, refund)))
                .hasMessageContaining("Completed sale required");
        var sold = new ProductionModels.Consumption(refund.sourcePartId(), request.variantId(), BigDecimal.ONE,
                request.occurredAt(), List.of(), ProductionModels.Trigger.DONE);
        tx.execute(s -> production().consume(order, sold, snapshot));
        var loss = tx.execute(s -> production().refundWaste(order, refund));
        var duplicate = tx.execute(s -> production().refundWaste(order, refund));
        assertThat(duplicate).isEqualTo(loss);
        assertThat(balance(raw)).isEqualByComparingTo("995.5");
    }

    @Test
    void certificationBlocksLegacyConsumptionButNotCommittedRetries() {
        var raw = create();
        opening(raw);
        var order =
                new InventoryIdentity(owner.tenantId(), owner.branchId(), owner.userId(), "ORDER");
        var request =
                new ProductionModels.Consumption(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        BigDecimal.ONE,
                        Instant.now(),
                        List.of(),
                        ProductionModels.Trigger.DONE);
        var snapshot =
                new ProductionModels.ConsumptionSnapshot(
                        "{\"recipeSnapshot\":true}",
                        List.of(
                                new ProductionModels.Component(
                                        raw.ingredientId(), BigDecimal.ONE, raw.baseUnit())));
        var before = tx.execute(s -> production().consume(order, request, snapshot));
        stocktake();
        var retry = tx.execute(s -> production().consume(order, request, snapshot));
        assertThat(retry).isEqualTo(before);
        assertThat(
                        tx.<ProductionModels.Document>execute(
                                s -> production().priorConsumption(order, request)))
                .isEqualTo(before);
        assertThatThrownBy(() -> sale(raw, "1", Instant.now()))
                .hasMessageContaining("Legacy consumption");
        assertThat(balance(raw)).isEqualByComparingTo("999");
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from inventory_processing_documents where operation='SALE'",
                                            Long.class))
                            .isEqualTo(1);
                    return null;
                });
    }

    @Test
    void isolatedOrderCutoverPreservesLegacyRetryAndAdvancesOnlyCommittedPrefix() {
        var raw = create();
        opening(raw);
        var order =
                new InventoryIdentity(owner.tenantId(), owner.branchId(), owner.userId(), "ORDER");
        var foreign =
                new InventoryIdentity(owner.tenantId(), UUID.randomUUID(), owner.userId(), "ORDER");
        var snapshot =
                new ProductionModels.ConsumptionSnapshot(
                        "{\"recipeSnapshot\":true}",
                        List.of(
                                new ProductionModels.Component(
                                        raw.ingredientId(), BigDecimal.ONE, raw.baseUnit())));
        Instant occurredAt = Instant.now();
        UUID variant = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        var legacy =
                new ProductionModels.Consumption(
                        UUID.randomUUID(),
                        variant,
                        BigDecimal.ONE,
                        occurredAt,
                        List.of(),
                        ProductionModels.Trigger.DONE);
        var legacyDocument = tx.execute(status -> production().consume(order, legacy, snapshot));
        var first =
                new ProductionModels.Consumption(
                        UUID.randomUUID(),
                        variant,
                        BigDecimal.ONE,
                        occurredAt,
                        List.of(),
                        ProductionModels.Trigger.DONE,
                        epoch,
                        1L,
                        UUID.randomUUID());
        assertCutoverConflict("SOURCE_UNCERTIFIED", order, first, snapshot);
        assertThat(
                        adminJdbc.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".inventory_order_consumption_streams where tenant_id=? and branch_id=?",
                                Long.class,
                                owner.tenantId(),
                                owner.branchId()))
                .isZero();

        adminJdbc.update(
                "insert into "
                        + schema
                        + ".inventory_order_consumption_streams "
                        + "(tenant_id,branch_id,source_epoch,certification_reference) values (?,?,?,?)",
                owner.tenantId(),
                owner.branchId(),
                epoch,
                "fixture-cutover-evidence");
        assertThat(
                        tx.<ProductionModels.Document>execute(
                                status -> production().priorConsumption(order, legacy)))
                .isEqualTo(legacyDocument);
        assertThat(
                        tx.<ProductionModels.Document>execute(
                                status -> production().consume(order, legacy, snapshot)))
                .isEqualTo(legacyDocument);

        var second =
                new ProductionModels.Consumption(
                        UUID.randomUUID(),
                        variant,
                        BigDecimal.ONE,
                        occurredAt,
                        List.of(),
                        ProductionModels.Trigger.SENT_WITHOUT_KDS,
                        epoch,
                        2L,
                        UUID.randomUUID());
        var stale =
                new ProductionModels.Consumption(
                        UUID.randomUUID(),
                        variant,
                        BigDecimal.ONE,
                        occurredAt,
                        List.of(),
                        ProductionModels.Trigger.DONE,
                        UUID.randomUUID(),
                        1L,
                        UUID.randomUUID());
        var lateLegacy =
                new ProductionModels.Consumption(
                        UUID.randomUUID(),
                        variant,
                        BigDecimal.ONE,
                        occurredAt,
                        List.of(),
                        ProductionModels.Trigger.DONE);
        assertCutoverConflict("SEQUENCED_SOURCE_REQUIRED", order, lateLegacy, snapshot);
        assertCutoverConflict("STALE_SOURCE_EPOCH", order, stale, snapshot);
        assertCutoverConflict("SOURCE_SEQUENCE_GAP", order, second, snapshot);
        assertCutoverConflict("SOURCE_UNCERTIFIED", foreign, first, snapshot);
        assertOrderCutoverState(raw, 0, 0, 1, "999");

        tx.executeWithoutResult(
                status -> {
                    production().consume(order, first, snapshot);
                    status.setRollbackOnly();
                });
        assertOrderCutoverState(raw, 0, 0, 1, "999");

        var firstDocument = tx.execute(status -> production().consume(order, first, snapshot));
        assertThat(
                        tx.<ProductionModels.Document>execute(
                                status -> production().priorConsumption(order, first)))
                .isEqualTo(firstDocument);
        assertThat(
                        tx.<ProductionModels.Document>execute(
                                status -> production().consume(order, first, snapshot)))
                .isEqualTo(firstDocument);
        var conflicting =
                new ProductionModels.Consumption(
                        first.sourcePartId(),
                        variant,
                        BigDecimal.ONE,
                        occurredAt,
                        List.of(),
                        ProductionModels.Trigger.DONE,
                        epoch,
                        1L,
                        UUID.randomUUID());
        assertCutoverConflict("STREAM_SLOT_CONFLICT", order, conflicting, snapshot);
        assertOrderCutoverState(raw, 1, 1, 2, "998");

        var secondDocument = tx.execute(status -> production().consume(order, second, snapshot));
        assertThat(secondDocument.documentId()).isNotEqualTo(firstDocument.documentId());
        assertOrderCutoverState(raw, 2, 2, 3, "997");
        assertThatThrownBy(this::stocktake)
                .isInstanceOfSatisfying(
                        InventoryException.class,
                        failure -> {
                            assertThat(failure.status()).isEqualTo(409);
                            assertThat(failure.errorCode()).isEqualTo("LEGACY_SOURCE_UNCERTIFIED");
                        });

        // Simulate an offline operator transition after the previous fixture prefix has drained.
        // This is fixture setup, not a runtime cutover API or evidence of producer certification.
        UUID nextEpoch = UUID.randomUUID();
        int changed =
                adminJdbc.update(
                        "update "
                                + schema
                                + ".inventory_order_consumption_streams "
                                + "set source_epoch=?, applied_through=0, certification_reference=? "
                                + "where tenant_id=? and branch_id=? and source_epoch=? and applied_through=2",
                        nextEpoch,
                        "fixture-epoch-rotation-evidence",
                        owner.tenantId(),
                        owner.branchId(),
                        epoch);
        assertThat(changed).isEqualTo(1);
        var oldEpoch =
                new ProductionModels.Consumption(
                        UUID.randomUUID(),
                        variant,
                        BigDecimal.ONE,
                        occurredAt,
                        List.of(),
                        ProductionModels.Trigger.DONE,
                        epoch,
                        3L,
                        UUID.randomUUID());
        assertCutoverConflict("STALE_SOURCE_EPOCH", order, oldEpoch, snapshot);
        assertOrderCutoverState(raw, 0, 2, 3, "997");
        var next =
                new ProductionModels.Consumption(
                        UUID.randomUUID(),
                        variant,
                        BigDecimal.ONE,
                        occurredAt,
                        List.of(),
                        ProductionModels.Trigger.DONE,
                        nextEpoch,
                        1L,
                        UUID.randomUUID());
        tx.execute(status -> production().consume(order, next, snapshot));
        assertOrderCutoverState(raw, 1, 3, 4, "996");
        tx.executeWithoutResult(
                status -> {
                    new InventoryRepository(jdbc).scope(owner);
                    assertThat(
                                    jdbc.queryForList(
                                            "select document_id from inventory_order_consumption_receipts "
                                                    + "where source_epoch=? order by source_sequence",
                                            UUID.class,
                                            epoch))
                            .containsExactly(
                                    firstDocument.documentId(), secondDocument.documentId());
                });

        var otherTenant = new InventoryIdentity(
                UUID.randomUUID(), owner.branchId(), owner.userId(), "ORDER");
        for (var outsideScope : List.of(foreign, otherTenant)) {
            tx.executeWithoutResult(
                    status -> {
                        new InventoryRepository(jdbc).scope(outsideScope);
                        assertThat(jdbc.queryForObject(
                                        "select count(*) from inventory_order_consumption_streams",
                                        Long.class))
                                .isZero();
                        assertThat(jdbc.queryForObject(
                                        "select count(*) from inventory_order_consumption_receipts",
                                        Long.class))
                                .isZero();
                    });
        }
    }

    private void assertCutoverConflict(
            String code,
            InventoryIdentity actor,
            ProductionModels.Consumption consumption,
            ProductionModels.ConsumptionSnapshot snapshot) {
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        status ->
                                                production().consume(actor, consumption, snapshot)))
                .isInstanceOfSatisfying(
                        InventoryException.class,
                        failure -> {
                            assertThat(failure.status()).isEqualTo(409);
                            assertThat(failure.errorCode()).isEqualTo(code);
                        });
    }

    private void assertOrderCutoverState(
            Ingredient raw, long prefix, long receipts, long sales, String quantity) {
        tx.executeWithoutResult(
                status -> {
                    new InventoryRepository(jdbc).scope(owner);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select applied_through from inventory_order_consumption_streams",
                                            Long.class))
                            .isEqualTo(prefix);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from inventory_order_consumption_receipts",
                                            Long.class))
                            .isEqualTo(receipts);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from inventory_processing_documents where operation='SALE'",
                                            Long.class))
                            .isEqualTo(sales);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from stock_movements where reason='SALE'",
                                            Long.class))
                            .isEqualTo(sales);
                });
        assertThat(balance(raw)).isEqualByComparingTo(quantity);
    }

    @Test
    void stocktakeTenantBranchAndCertificateFailClosed() {
        var raw = create();
        var st = stocktake();
        var other =
                new InventoryIdentity(owner.tenantId(), UUID.randomUUID(), owner.userId(), "OWNER");
        assertThatThrownBy(() -> tx.execute(s -> stocktakes().get(other, st.stocktakeId())))
                .hasMessageContaining("not found");
        var stranger =
                new InventoryIdentity(UUID.randomUUID(), owner.branchId(), owner.userId(), "OWNER");
        assertThatThrownBy(() -> tx.execute(s -> stocktakes().get(stranger, st.stocktakeId())))
                .hasMessageContaining("not found");
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                new StocktakeService(
                                                                new InventoryRepository(jdbc),
                                                                "",
                                                                "")
                                                        .create(
                                                                owner,
                                                                UUID.randomUUID(),
                                                                new StocktakeModels.Create(
                                                                        StocktakeModels.Scope.ALL,
                                                                        null))))
                .hasMessageContaining("not been certified");
        assertThat(balance(raw)).isEqualByComparingTo("0");
    }

    @Test
    void approvalRejectsStaleReviewAfterLocalStockWriter() {
        var raw = create();
        opening(raw);
        var st = submit(count(stocktake(), raw.ingredientId(), "999"));
        var quote = review(st);
        var out = semi();
        var b = draft(raw, out);
        post(b, productionInput(raw, "1000", Instant.now(), 60, "0"));
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                stocktakes()
                                                        .approve(
                                                                owner,
                                                                st.stocktakeId(),
                                                                StocktakeService.etag(st),
                                                                UUID.randomUUID(),
                                                                new StocktakeModels.Approve(
                                                                        quote.fingerprint(),
                                                                        "Confirmed",
                                                                        StocktakeModels.ReviewInput
                                                                                .defaults()))))
                .hasMessageContaining("Review changed");
        assertThat(balance(raw)).isEqualByComparingTo("900");
    }

    @Test
    void branchRevisionRollsBackWithMovementAndDoesNotLeakAcrossScopes() {
        var raw = create();
        opening(raw);
        long initial =
                tx.execute(
                        s -> {
                            var r = new InventoryRepository(jdbc);
                            r.scope(owner);
                            return r.localRevision(owner);
                        });
        assertThat(initial).isEqualTo(1);
        tx.execute(
                s -> {
                    service.opening(
                            new InventoryIdentity(
                                    owner.tenantId(), UUID.randomUUID(), owner.userId(), "OWNER"),
                            raw.ingredientId(),
                            new Opening(UUID.randomUUID(), BigDecimal.ONE, BigDecimal.ONE));
                    s.setRollbackOnly();
                    return null;
                });
        assertThat(
                        tx.<Long>execute(
                                s -> {
                                    var r = new InventoryRepository(jdbc);
                                    r.scope(owner);
                                    return r.localRevision(owner);
                                }))
                .isEqualTo(initial);
        var other =
                new InventoryIdentity(owner.tenantId(), UUID.randomUUID(), owner.userId(), "OWNER");
        assertThat(
                        tx.<Long>execute(
                                s -> {
                                    var r = new InventoryRepository(jdbc);
                                    r.scope(other);
                                    return r.localRevision(other);
                                }))
                .isZero();
    }

    @Test
    void concurrentStocktakeApprovalHasOneEffectAndOriginalResponse() throws Exception {
        var raw = create();
        opening(raw);
        var submitted = submit(count(stocktake(), raw.ingredientId(), "999"));
        var quote = review(submitted);
        UUID key = UUID.randomUUID();
        var input =
                new StocktakeModels.Approve(
                        quote.fingerprint(), "Confirmed", StocktakeModels.ReviewInput.defaults());
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<StocktakeModels.Stocktake> action =
                    () ->
                            tx.execute(
                                    s ->
                                            stocktakes()
                                                    .approve(
                                                            owner,
                                                            submitted.stocktakeId(),
                                                            StocktakeService.etag(submitted),
                                                            key,
                                                            input));
            var futures = pool.invokeAll(List.of(action, action));
            assertThat(futures.get(0).get()).isEqualTo(futures.get(1).get());
            assertThat(balance(raw)).isEqualByComparingTo("999");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void excessCountWithExplicitKnownZeroCostCreatesAcquisitionAndReferencesDetail() {
        var raw = create();
        var submitted = submit(count(stocktake(), raw.ingredientId(), "5"));
        var valuation =
                new StocktakeModels.ReviewInput(
                        Map.of(submitted.details().getFirst().detailId(), BigDecimal.ZERO),
                        "Confirmed donated goods valuation");
        var quote = tx.execute(s -> stocktakes().review(owner, submitted.stocktakeId(), valuation));
        var done =
                tx.execute(
                        s ->
                                stocktakes()
                                        .approve(
                                                owner,
                                                submitted.stocktakeId(),
                                                StocktakeService.etag(submitted),
                                                UUID.randomUUID(),
                                                new StocktakeModels.Approve(
                                                        quote.fingerprint(),
                                                        "Confirmed",
                                                        valuation)));
        assertThat(done.status()).isEqualTo("APPROVED");
        assertThat(balance(raw)).isEqualByComparingTo("5");
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select cost_quantity from ingredients where ingredient_id=?",
                                            BigDecimal.class,
                                            raw.ingredientId()))
                            .isEqualByComparingTo("5");
                    assertThat(
                                    jdbc.queryForObject(
                                            "select ref_id from stock_movements where ingredient_id=?",
                                            UUID.class,
                                            raw.ingredientId()))
                            .isEqualTo(done.details().getFirst().detailId());
                    return null;
                });
    }

    @Test
    void finalizedStocktakeAndOldRoundCannotBeMutated() {
        var raw = create();
        opening(raw);
        var submitted = submit(count(stocktake(), raw.ingredientId(), "1000"));
        var quote = review(submitted);
        var done =
                tx.execute(
                        s ->
                                stocktakes()
                                        .approve(
                                                owner,
                                                submitted.stocktakeId(),
                                                StocktakeService.etag(submitted),
                                                UUID.randomUUID(),
                                                new StocktakeModels.Approve(
                                                        quote.fingerprint(),
                                                        "Confirmed",
                                                        StocktakeModels.ReviewInput.defaults())));
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            new InventoryRepository(jdbc).scope(owner);
                                            jdbc.update(
                                                    "update inventory_stocktakes set status='OPEN' where stocktake_id=?",
                                                    done.stocktakeId());
                                            return null;
                                        }))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            new InventoryRepository(jdbc).scope(owner);
                                            jdbc.update(
                                                    "update inventory_stocktake_details set counted_qty=1 where round_id=?",
                                                    done.roundId());
                                            return null;
                                        }))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void historicalProductionCannotCrossActiveStocktakeCut() {
        var raw = create();
        opening(raw);
        var output = semi();
        var b = draft(raw, output);
        var historical = Instant.now().minusSeconds(1);
        stocktake();
        assertThatThrownBy(() -> post(b, productionInput(raw, "1000", historical, 60, "0")))
                .hasMessageContaining("crosses a stocktake cut");
        assertThat(balance(raw)).isEqualByComparingTo("1000");
        assertThat(balance(output)).isEqualByComparingTo("0");
    }

    @Test
    void receiptAndProductionDuringCountNormalizePhysical102ToSnapshot95() {
        var raw = create();
        tx.execute(
                s ->
                        service.opening(
                                owner,
                                raw.ingredientId(),
                                new Opening(
                                        UUID.randomUUID(),
                                        new BigDecimal("100"),
                                        new BigDecimal("2"))));
        var st = stocktake();
        var p = purchases();
        confirm(
                p,
                tx.execute(
                        s ->
                                p.create(
                                        owner,
                                        UUID.randomUUID(),
                                        input(raw.ingredientId(), "10", "2", "PAID", null))),
                false);
        var output = semi();
        var batch = draft(raw, output);
        var at = Instant.now();
        var actual =
                new ProductionModels.ConfirmInput(
                        UUID.randomUUID(),
                        new BigDecimal("100"),
                        at,
                        at.plusSeconds(3600),
                        List.of(
                                new ProductionModels.ActualInput(
                                        raw.ingredientId(), new BigDecimal("3"), raw.baseUnit())),
                        BigDecimal.ZERO,
                        "Actual production after stocktake snapshot");
        post(batch, actual);
        assertThat(balance(raw)).isEqualByComparingTo("107");
        var d = st.details().getFirst();
        var part =
                new StocktakeModels.CountPart(
                        "shelf",
                        new BigDecimal("102"),
                        "g",
                        Instant.now(),
                        new BigDecimal("7"),
                        "Receipt +10 and production -3 physically reconciled");
        var counted =
                tx.execute(
                        s ->
                                stocktakes()
                                        .count(
                                                owner,
                                                st.stocktakeId(),
                                                d.detailId(),
                                                StocktakeService.etag(st),
                                                new StocktakeModels.Count(
                                                        List.of(part),
                                                        StocktakeModels.Reason.COUNT_ERROR)));
        assertThat(counted.details().getFirst().countedQty()).isEqualByComparingTo("95");
        var submitted = submit(counted);
        var quote = review(submitted);
        assertThat(quote.lines().getFirst().projectedQty()).isEqualByComparingTo("102");
        tx.execute(
                s ->
                        stocktakes()
                                .approve(
                                        owner,
                                        submitted.stocktakeId(),
                                        StocktakeService.etag(submitted),
                                        UUID.randomUUID(),
                                        new StocktakeModels.Approve(
                                                quote.fingerprint(),
                                                "No unresolved physical movements",
                                                StocktakeModels.ReviewInput.defaults())));
        assertThat(balance(raw)).isEqualByComparingTo("102");
    }

    @Test
    void countUsesSnapshottedConversionAndRejectsStaleEtag() {
        var raw = create();
        opening(raw);
        var st = stocktake();
        var d = st.details().getFirst();
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    jdbc.update(
                            "update ingredient_units set factor_to_base=2000 where tenant_id=? and ingredient_id=? and unit_name='kg'",
                            owner.tenantId(),
                            raw.ingredientId());
                    return null;
                });
        var part =
                new StocktakeModels.CountPart(
                        "shelf",
                        BigDecimal.ONE,
                        "kg",
                        Instant.now(),
                        BigDecimal.ZERO,
                        "Physical conversion confirmed against snapshot");
        var input = new StocktakeModels.Count(List.of(part), null);
        var counted =
                tx.execute(
                        s ->
                                stocktakes()
                                        .count(
                                                owner,
                                                st.stocktakeId(),
                                                d.detailId(),
                                                StocktakeService.etag(st),
                                                input));
        assertThat(counted.details().getFirst().countedQty()).isEqualByComparingTo("1000");
        assertThat(counted.details().getFirst().snapshotUnits().get("kg"))
                .isEqualByComparingTo("1000");
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                stocktakes()
                                                        .count(
                                                                owner,
                                                                st.stocktakeId(),
                                                                d.detailId(),
                                                                StocktakeService.etag(st),
                                                                input)))
                .isInstanceOfSatisfying(
                        InventoryException.class, e -> assertThat(e.status()).isEqualTo(412));
        assertThat(tx.execute(s -> stocktakes().get(owner, st.stocktakeId())).version())
                .isEqualTo(counted.version());
    }

    @Test
    void rawStocktakeTablesEnforceNativeSqlTenantAndBranchRls() {
        var raw = create();
        opening(raw);
        var submitted = submit(count(stocktake(), raw.ingredientId(), "999"));
        var quote = review(submitted);
        tx.execute(
                s ->
                        stocktakes()
                                .approve(
                                        owner,
                                        submitted.stocktakeId(),
                                        StocktakeService.etag(submitted),
                                        UUID.randomUUID(),
                                        new StocktakeModels.Approve(
                                                quote.fingerprint(),
                                                "Confirmed",
                                                StocktakeModels.ReviewInput.defaults())));
        var tables =
                List.of(
                        "inventory_only_certifications",
                        "inventory_stocktakes",
                        "inventory_stocktake_rounds",
                        "inventory_stocktake_details",
                        "inventory_stocktake_claims",
                        "inventory_stocktake_audit",
                        "inventory_stocktake_operations",
                        "inventory_stocktake_adjustments",
                        "inventory_branch_revisions",
                        "inventory_local_changes");
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    for (String table : tables) {
                        assertThat(jdbc.queryForObject("select count(*) from " + table, Long.class))
                                .as(table)
                                .isPositive();
                    }
                    return null;
                });
        for (var other :
                List.of(
                        new InventoryIdentity(
                                owner.tenantId(), UUID.randomUUID(), owner.userId(), "OWNER"),
                        new InventoryIdentity(
                                UUID.randomUUID(), owner.branchId(), owner.userId(), "OWNER"))) {
            tx.execute(
                    s -> {
                        new InventoryRepository(jdbc).scope(other);
                        for (String table : tables) {
                            assertThat(
                                            jdbc.queryForObject(
                                                    "select count(*) from " + table, Long.class))
                                    .as(table)
                                    .isZero();
                        }
                        return null;
                    });
        }
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            new InventoryRepository(jdbc).scope(owner);
                                            jdbc.update(
                                                    "insert into inventory_only_certifications"
                                                            + "(tenant_id,branch_id,reference,certified_by) "
                                                            + "values (?,?,?,?)",
                                                    UUID.randomUUID(),
                                                    owner.branchId(),
                                                    "forged",
                                                    owner.userId());
                                            return null;
                                        }))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void productionThenSaleConsumesSemiFinishedOnlyAndPreservesCostAndSnapshot() {
        var raw = create();
        var out = semi();
        opening(raw);
        var batch = draft(raw, out);
        var posted =
                post(batch, productionInput(raw, "1000", Instant.now().minusSeconds(60), 60, "0"));
        assertThat(posted.lines()).hasSize(2);
        assertThat(balance(raw)).isEqualByComparingTo("900");
        assertThat(balance(out)).isEqualByComparingTo("1000");
        assertThat(tx.execute(s -> service.get(owner, out.ingredientId())).avgCost())
                .isEqualByComparingTo("0.20");
        var consumed = sale(out, "150", Instant.now());
        assertThat(consumed.warnings()).isEmpty();
        assertThat(balance(out)).isEqualByComparingTo("850");
        assertThat(balance(raw)).isEqualByComparingTo("900");
        assertThat(
                        tx.execute(s -> production().lots(owner, out.ingredientId()))
                                .getFirst()
                                .remainingQuantity())
                .isEqualByComparingTo("850");
        assertThat(tx.execute(s -> production().batch(owner, batch.batchId())).recipe().recipeId())
                .isEqualTo(batch.recipe().recipeId());
    }

    @Test
    void fefoSplitsAcrossLotsAndNeverAllocatesExpiredStock() {
        var raw = create();
        var out = semi();
        opening(raw);
        var at = Instant.now().minusSeconds(60);
        var early = draft(raw, out);
        post(early, productionInput(raw, "1000", at, 10, "0"));
        var late = draft(raw, out);
        post(late, productionInput(raw, "1000", at, 20, "0"));
        sale(out, "1500", Instant.now());
        var lots = tx.execute(s -> production().lots(owner, out.ingredientId()));
        assertThat(lots.get(0).remainingQuantity()).isEqualByComparingTo("0");
        assertThat(lots.get(1).remainingQuantity()).isEqualByComparingTo("500");
        var expiredOut = semi();
        post(
                draft(raw, expiredOut),
                productionInput(raw, "1000", Instant.now().minusSeconds(7200), 60, "0"));
        var consumed = sale(expiredOut, "100", Instant.now());
        assertThat(consumed.warnings()).anyMatch(v -> v.startsWith("PENDING_LOT"));
        assertThat(
                        tx.execute(s -> production().lots(owner, expiredOut.ingredientId()))
                                .getFirst()
                                .remainingQuantity())
                .isEqualByComparingTo("1000");
    }

    @Test
    void negativeStockAndLateBatchReconcileWithoutASecondSaleMovement() {
        var raw = create();
        var out = semi();
        opening(raw);
        var saleAt = Instant.now().minusSeconds(30);
        var consumed = sale(out, "100", saleAt);
        assertThat(balance(out)).isEqualByComparingTo("-100");
        assertThat(consumed.warnings()).anyMatch(v -> v.startsWith("NEGATIVE_STOCK"));
        assertThat(consumed.lines().getFirst().unitCost()).isNull();
        post(draft(raw, out), productionInput(raw, "1000", saleAt.minusSeconds(60), 60, "0"));
        assertThat(balance(out)).isEqualByComparingTo("900");
        assertThat(tx.<List<ProductionModels.Deficit>>execute(s -> production().deficits(owner)))
                .isEmpty();
        var before =
                tx.execute(
                        s -> {
                            new InventoryRepository(jdbc).scope(owner);
                            return jdbc.queryForObject(
                                    "select count(*) from stock_movements where tenant_id=? and ingredient_id=?",
                                    Long.class,
                                    owner.tenantId(),
                                    out.ingredientId());
                        });
        assertThat(tx.<Integer>execute(s -> production().resolveCosts(owner))).isEqualTo(1);
        var resolved = tx.execute(s -> production().document(owner, consumed.documentId()));
        assertThat(resolved.lines().getFirst().unitCost()).isEqualByComparingTo("0.20");
        var after =
                tx.execute(
                        s -> {
                            new InventoryRepository(jdbc).scope(owner);
                            return jdbc.queryForObject(
                                    "select count(*) from stock_movements where tenant_id=? and ingredient_id=?",
                                    Long.class,
                                    owner.tenantId(),
                                    out.ingredientId());
                        });
        assertThat(before).isEqualTo(after);
    }

    @Test
    void newProductionAfterConsumptionCannotFabricateHistoricalLotTrace() {
        var raw = create();
        var out = semi();
        opening(raw);
        var at = Instant.now().minusSeconds(60);
        sale(out, "100", at);
        post(draft(raw, out), productionInput(raw, "1000", Instant.now().minusSeconds(1), 60, "0"));
        assertThat(tx.<List<ProductionModels.Deficit>>execute(s -> production().deficits(owner)))
                .hasSize(1);
        assertThat(
                        tx.execute(s -> production().lots(owner, out.ingredientId()))
                                .getFirst()
                                .remainingQuantity())
                .isEqualByComparingTo("1000");
    }

    @Test
    void pendingCostsResolveAfterActualAcquisitionAndRemainBlankInStockExport() {
        var raw = create();
        var out = semi();
        var posted =
                post(
                        draft(raw, out),
                        productionInput(raw, "1000", Instant.now().minusSeconds(60), 60, "0"));
        assertThat(posted.lines()).allMatch(l -> l.unitCost() == null);
        var query =
                new StockQueryService(
                        new InventoryRepository(jdbc), new StockQueryRepository(jdbc), 10000);
        assertThat(tx.execute(s -> query.balance(owner, out.ingredientId())).stockValue()).isNull();
        assertThat(
                        tx.<byte[]>execute(
                                s -> query.exportBalances(owner, out.ingredientCode(), true, null)))
                .isNotEmpty();
        var purchases = purchases();
        var receipt =
                tx.execute(
                        s ->
                                purchases.create(
                                        owner,
                                        UUID.randomUUID(),
                                        input(raw.ingredientId(), "1000", "2", "PAID", null)));
        confirm(purchases, receipt, true);
        assertThat(tx.<Integer>execute(s -> production().resolveCosts(owner))).isEqualTo(2);
        var resolved = tx.execute(s -> production().document(owner, posted.documentId()));
        assertThat(resolved.lines()).allMatch(l -> l.unitCost() != null);
        assertThat(tx.execute(s -> service.get(owner, out.ingredientId())).avgCost())
                .isEqualByComparingTo("0.20");
        assertThat(tx.<Integer>execute(s -> production().resolveCosts(owner))).isZero();
    }

    @Test
    void yieldLossAndFailedBatchAreNotDoubleWrittenAsWaste() {
        var raw = create();
        var out = semi();
        opening(raw);
        post(
                draft(raw, out),
                productionInput(raw, "900", Instant.now().minusSeconds(60), 60, "20"));
        assertThat(tx.execute(s -> service.get(owner, out.ingredientId())).avgCost())
                .isEqualByComparingTo("0.20");
        var failed =
                post(
                        draft(raw, out),
                        productionInput(raw, "0", Instant.now().minusSeconds(60), 60, "0"));
        assertThat(failed.lines()).hasSize(1);
        assertThat(failed.abnormalLoss()).isEqualByComparingTo("200");
        assertThat(balance(raw)).isEqualByComparingTo("800");
        assertThat(balance(out)).isEqualByComparingTo("900");
    }

    @Test
    void productionConfirmIsIdempotentUnderConcurrentRetry() throws Exception {
        var raw = create();
        var out = semi();
        opening(raw);
        var batch = draft(raw, out);
        var request = productionInput(raw, "1000", Instant.now().minusSeconds(60), 60, "0");
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<ProductionModels.Document> call = () -> post(batch, request);
            var a = pool.submit(call);
            var b = pool.submit(call);
            assertThat(a.get().documentId()).isEqualTo(b.get().documentId());
        }
        assertThat(balance(raw)).isEqualByComparingTo("900");
        assertThat(balance(out)).isEqualByComparingTo("1000");
        var changed =
                new ProductionModels.ConfirmInput(
                        request.confirmKey(),
                        new BigDecimal("900"),
                        request.producedAt(),
                        request.expiresAt(),
                        request.inputs(),
                        BigDecimal.ZERO,
                        "Changed");
        assertThatThrownBy(() -> post(batch, changed)).hasMessageContaining("different content");
    }

    @Test
    void productionTransactionRollsBackAllStockAndLotWrites() {
        var raw = create();
        var out = semi();
        opening(raw);
        var b = draft(raw, out);
        var request = productionInput(raw, "1000", Instant.now().minusSeconds(60), 60, "0");
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            production()
                                                    .confirm(
                                                            owner,
                                                            b.batchId(),
                                                            ProductionService.etag(b),
                                                            request);
                                            throw new IllegalStateException(
                                                    "Simulated post failure");
                                        }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(balance(raw)).isEqualByComparingTo("1000");
        assertThat(balance(out)).isZero();
        assertThat(
                        tx.<List<ProductionModels.Lot>>execute(
                                s -> production().lots(owner, out.ingredientId())))
                .isEmpty();
        assertThat(tx.execute(s -> production().batch(owner, b.batchId())).status())
                .isEqualTo("DRAFT");
    }

    @Test
    void unusedBatchCanBeReversedButConsumedBatchCannot() {
        var raw = create();
        var out = semi();
        opening(raw);
        var b = draft(raw, out);
        post(b, productionInput(raw, "1000", Instant.now().minusSeconds(60), 60, "0"));
        tx.execute(
                s ->
                        production()
                                .reverse(
                                        owner,
                                        b.batchId(),
                                        new ProductionModels.Reversal(
                                                UUID.randomUUID(),
                                                "Wrong document, no physical preparation")));
        assertThat(balance(raw)).isEqualByComparingTo("1000");
        assertThat(balance(out)).isZero();
        var next = draft(raw, out);
        post(next, productionInput(raw, "1000", Instant.now().minusSeconds(60), 60, "0"));
        sale(out, "100", Instant.now());
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                production()
                                                        .reverse(
                                                                owner,
                                                                next.batchId(),
                                                                new ProductionModels.Reversal(
                                                                        UUID.randomUUID(),
                                                                        "Cannot restore consumed product"))))
                .hasMessageContaining("Subsequent");
    }

    @Test
    void purchasedLotsUseEarliestValidThenUndatedAndRequireSeparateDisposalApproval() {
        var raw = create();
        var out = semi();
        var p = purchases();
        for (int day : List.of(5, -1, 1)) {
            var line = new PurchaseModels.LineInput(raw.ingredientId(), "Tea", "g", new BigDecimal("80"),
                    BigDecimal.TEN, null, "LOT" + day,
                    LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")).plusDays(day));
            var receipt = tx.execute(s -> p.create(owner, UUID.randomUUID(),
                    new PurchaseModels.DraftInput(null, "PAID", "CASH", List.of(line))));
            confirm(p, receipt, false);
        }
        var plain = tx.execute(s -> p.create(owner, UUID.randomUUID(),
                input(raw.ingredientId(), "40", "10", "PAID", null)));
        confirm(p, plain, false);
        post(draft(raw, out), productionInput(raw, "1000", Instant.now(), 60, "0"));
        var lots = tx.execute(s -> production().expiryLots(owner)).lots().stream()
                .filter(l -> l.ingredientId().equals(raw.ingredientId())).toList();
        assertThat(lots).extracting(ExpiryModels.Entry::lotCode).containsExactly("LOT-1", "LOT5");
        assertThat(lots.getLast().remaining()).isEqualByComparingTo("60");
        post(draft(raw, out), productionInput(raw, "1000", Instant.now(), 60, "0"));
        var batch = draft(raw, out);
        assertThatThrownBy(() -> post(batch, productionInput(raw, "1000", Instant.now(), 60, "0")))
                .isInstanceOf(InventoryException.class);
        assertThat(balance(raw)).isEqualByComparingTo("80");
        var staff = new InventoryIdentity(owner.tenantId(), owner.branchId(), UUID.randomUUID(), "STOREKEEPER");
        var other = new InventoryIdentity(owner.tenantId(), UUID.randomUUID(), UUID.randomUUID(), "OWNER");
        var foreign = new InventoryIdentity(UUID.randomUUID(), owner.branchId(), UUID.randomUUID(), "OWNER");
        var yes = new ExpiryModels.Decision(true);
        var no = new ExpiryModels.Decision(false);
        var lot = lots.getFirst().lotId();
        var proposal = new ExpiryModels.Proposal(UUID.randomUUID(), lot, BigDecimal.TEN, "Expired");
        assertThatThrownBy(() -> tx.execute(s -> production().proposeExpiry(owner, proposal)))
                .isInstanceOf(InventoryException.class);
        tx.execute(s -> production().proposeExpiry(staff, proposal));
        tx.execute(s -> production().proposeExpiry(staff, proposal));
        for (var who : List.of(staff, other, foreign,
                new InventoryIdentity(owner.tenantId(), owner.branchId(), staff.userId(), "MANAGER"))) {
            assertThatThrownBy(() -> tx.execute(s -> production().decideExpiry(who, proposal.requestId(), yes)))
                    .isInstanceOf(InventoryException.class);
        }
        tx.execute(s -> production().decideExpiry(owner, proposal.requestId(), no));
        assertThat(balance(raw)).isEqualByComparingTo("80");
        var next = new ExpiryModels.Proposal(UUID.randomUUID(), lot, BigDecimal.TEN, "Expired");
        tx.execute(s -> production().proposeExpiry(staff, next));
        var first = tx.execute(s -> production().decideExpiry(owner, next.requestId(), yes));
        var retry = tx.execute(s -> production().decideExpiry(owner, next.requestId(), yes));
        assertThat(first.documentId()).isNotNull().isEqualTo(retry.documentId());
        assertThat(balance(raw)).isEqualByComparingTo("70");
    }

    @Test
    void expiredLotWasteHasOneStockEffectAndDoesNotReturnRawInputs() {
        var raw = create();
        var out = semi();
        opening(raw);
        post(
                draft(raw, out),
                productionInput(raw, "1000", Instant.now().minusSeconds(7200), 60, "0"));
        var lot = tx.execute(s -> production().lots(owner, out.ingredientId())).getFirst();
        var request =
                new ProductionModels.Waste(UUID.randomUUID(), new BigDecimal("1000"), "EXPIRED");
        assertThatThrownBy(() -> tx.execute(s -> production().waste(owner, lot.lotId(), request)))
                .isInstanceOf(InventoryException.class);
        var staff = new InventoryIdentity(owner.tenantId(), owner.branchId(), UUID.randomUUID(), "STOREKEEPER");
        var proposal = new ExpiryModels.Proposal(UUID.randomUUID(), lot.lotId(), request.quantity(), "Expired");
        tx.execute(s -> production().proposeExpiry(staff, proposal));
        var yes = new ExpiryModels.Decision(true);
        var first = tx.execute(s -> production().decideExpiry(owner, proposal.requestId(), yes));
        var retry = tx.execute(s -> production().decideExpiry(owner, proposal.requestId(), yes));
        assertThat(first.documentId()).isEqualTo(retry.documentId());
        assertThat(balance(out)).isZero();
        assertThat(balance(raw)).isEqualByComparingTo("900");
    }

    @Test
    void productionIsBranchAndTenantScopedAndPostedHistoryIsImmutable() {
        var raw = create();
        var out = semi();
        opening(raw);
        var b = draft(raw, out);
        post(b, productionInput(raw, "1000", Instant.now().minusSeconds(60), 60, "0"));
        var other =
                new InventoryIdentity(owner.tenantId(), UUID.randomUUID(), owner.userId(), "OWNER");
        assertThatThrownBy(() -> tx.execute(s -> production().batch(other, b.batchId())))
                .hasMessageContaining("not found");
        var foreign =
                new InventoryIdentity(UUID.randomUUID(), owner.branchId(), owner.userId(), "OWNER");
        assertThatThrownBy(() -> tx.execute(s -> production().batch(foreign, b.batchId())))
                .hasMessageContaining("not found");
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            new InventoryRepository(jdbc).scope(owner);
                                            jdbc.update(
                                                    "update production_batches set status='DRAFT' where batch_id=?",
                                                    b.batchId());
                                            return null;
                                        }))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void semiFinishedOpeningIsForbiddenAndDraftCancelNeverChangesStock() {
        var raw = create();
        var out = semi();
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                service.opening(
                                                        owner,
                                                        out.ingredientId(),
                                                        new Opening(
                                                                UUID.randomUUID(),
                                                                BigDecimal.ONE,
                                                                BigDecimal.ONE))))
                .hasMessageContaining("production batches");
        var b = draft(raw, out);
        tx.execute(
                s -> {
                    production().cancel(owner, b.batchId(), ProductionService.etag(b));
                    return null;
                });
        assertThat(balance(raw)).isZero();
        assertThat(balance(out)).isZero();
        assertThatThrownBy(
                        () ->
                                post(
                                        b,
                                        productionInput(
                                                raw,
                                                "1000",
                                                Instant.now().minusSeconds(60),
                                                60,
                                                "0")))
                .hasMessageContaining("Batch changed");
    }

    @Test
    void multilevelProductionConsumesStockedIntermediateInsteadOfExplodingItsRawRecipe() {
        var raw = create();
        var intermediate = semi();
        var out = semi();
        opening(raw);
        var at = Instant.now().minusSeconds(60);
        post(draft(raw, intermediate), productionInput(raw, "1000", at, 60, "0"));
        post(
                draft(intermediate, out),
                productionInput(intermediate, "200", at.plusSeconds(1), 60, "0"));
        assertThat(balance(raw)).isEqualByComparingTo("900");
        assertThat(balance(intermediate)).isEqualByComparingTo("900");
        assertThat(balance(out)).isEqualByComparingTo("200");
        assertThat(tx.execute(s -> service.get(owner, out.ingredientId())).avgCost())
                .isEqualByComparingTo("0.10");
    }

    @Test
    void normalYieldLossIsAbsorbedIntoActualGoodOutputCost() {
        var raw = create();
        var out = semi();
        opening(raw);
        post(draft(raw, out), productionInput(raw, "900", Instant.now().minusSeconds(60), 60, "0"));
        assertThat(balance(raw)).isEqualByComparingTo("900");
        assertThat(balance(out)).isEqualByComparingTo("900");
        assertThat(tx.execute(s -> service.get(owner, out.ingredientId())).avgCost())
                .isEqualByComparingTo("0.22");
    }

    @Test
    void consumptionSourcePartIsExactlyOnceAndCannotChangeTriggerOrQuantity() {
        var raw = create();
        var out = semi();
        opening(raw);
        post(
                draft(raw, out),
                productionInput(raw, "1000", Instant.now().minusSeconds(60), 60, "0"));
        var who =
                new InventoryIdentity(owner.tenantId(), owner.branchId(), owner.userId(), "ORDER");
        var request =
                new ProductionModels.Consumption(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        BigDecimal.ONE,
                        Instant.now(),
                        List.of(),
                        ProductionModels.Trigger.DONE);
        var snapshot =
                new ProductionModels.ConsumptionSnapshot(
                        "{\"version\":1}",
                        List.of(
                                new ProductionModels.Component(
                                        out.ingredientId(), new BigDecimal("100"), "ml")));
        var first = tx.execute(s -> production().consume(who, request, snapshot));
        var replay = tx.execute(s -> production().consume(who, request, snapshot));
        assertThat(first.documentId()).isEqualTo(replay.documentId());
        assertThat(balance(out)).isEqualByComparingTo("900");
        var changed =
                new ProductionModels.Consumption(
                        request.sourcePartId(),
                        request.variantId(),
                        BigDecimal.TEN,
                        request.occurredAt(),
                        List.of(),
                        ProductionModels.Trigger.SENT_WITHOUT_KDS);
        assertThatThrownBy(() -> tx.execute(s -> production().consume(who, changed, snapshot)))
                .hasMessageContaining("different content");

        var manual = new ProductionModels.Consumption(
                UUID.randomUUID(), request.variantId(), BigDecimal.ONE, request.occurredAt(), List.of(),
                ProductionModels.Trigger.SENT_WITHOUT_KDS);
        var receipt = tx.execute(s -> production().consume(who, manual, snapshot));
        var duplicate = tx.execute(s -> production().consume(who, manual, snapshot));
        assertThat(receipt.documentId()).isEqualTo(duplicate.documentId());
        assertThat(balance(out)).isEqualByComparingTo("800");
    }

    @Test
    void shelfLifePolicyCanChangeWithoutExtendingExistingLotExpiry() {
        var raw = create();
        var out = semi();
        opening(raw);
        post(
                draft(raw, out),
                productionInput(raw, "1000", Instant.now().minusSeconds(60), 60, "0"));
        var oldLot = tx.execute(s -> production().lots(owner, out.ingredientId())).getFirst();
        var patch = new PatchIngredient();
        patch.setShelfLifeMinutes(240);
        tx.execute(
                s ->
                        service.patch(
                                owner,
                                out.ingredientId(),
                                InventoryService.etag(service.get(owner, out.ingredientId())),
                                patch));
        assertThat(tx.execute(s -> service.get(owner, out.ingredientId())).shelfLifeMinutes())
                .isEqualTo(240);
        assertThat(
                        tx.execute(s -> production().lots(owner, out.ingredientId()))
                                .getFirst()
                                .expiresAt())
                .isEqualTo(oldLot.expiresAt());
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            new InventoryRepository(jdbc).scope(owner);
                                            jdbc.update(
                                                    "update production_lots set expires_at=expires_at+interval '1 hour' where lot_id=?",
                                                    oldLot.lotId());
                                            return null;
                                        }))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void tenantAndBranchRlsFailClosedAndConnectionDoesNotLeak() {
        var i = create();
        assertThat(jdbc.queryForObject("select count(*) from ingredients", Long.class)).isZero();
        var other =
                new InventoryIdentity(UUID.randomUUID(), owner.branchId(), owner.userId(), "OWNER");
        assertThatThrownBy(() -> tx.execute(s -> service.get(other, i.ingredientId())))
                .hasMessageContaining("not found");
        var request = new Opening(UUID.randomUUID(), new BigDecimal("3"), new BigDecimal("4"));
        tx.execute(s -> service.opening(owner, i.ingredientId(), request));
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc)
                            .scope(
                                    new InventoryIdentity(
                                            owner.tenantId(),
                                            UUID.randomUUID(),
                                            owner.userId(),
                                            "OWNER"));
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from stock_balances", Long.class))
                            .isZero();
                    return null;
                });
        assertThat(jdbc.queryForObject("select count(*) from stock_balances", Long.class)).isZero();
    }

    @Test
    void concurrentRetryCommitsExactlyOneReceiptAndMovement() throws Exception {
        var i = create();
        var request = new Opening(UUID.randomUUID(), new BigDecimal("2"), new BigDecimal("5"));
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Receipt> call =
                    () -> tx.execute(s -> service.opening(owner, i.ingredientId(), request));
            var a = pool.submit(call);
            var b = pool.submit(call);
            assertThat(a.get().receiptId()).isEqualTo(b.get().receiptId());
        }
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from stock_movements where ingredient_id=?",
                                            Long.class,
                                            i.ingredientId()))
                            .isEqualTo(1);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select quantity from stock_balances where ingredient_id=?",
                                            BigDecimal.class,
                                            i.ingredientId()))
                            .isEqualByComparingTo("2");
                    return null;
                });
    }

    @Test
    void exceptionRollsBackReceiptMovementAndBalanceTogether() {
        var i = create();
        var request = new Opening(UUID.randomUUID(), BigDecimal.ONE, BigDecimal.ONE);
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            service.opening(owner, i.ingredientId(), request);
                                            throw new IllegalStateException(
                                                    "Simulated failure before commit");
                                        }))
                .isInstanceOf(IllegalStateException.class);
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    for (String table :
                            List.of("stock_receipts", "stock_movements", "stock_balances")) {
                        assertThat(
                                        jdbc.queryForObject(
                                                "select count(*) from "
                                                        + table
                                                        + " where ingredient_id=?",
                                                Long.class,
                                                i.ingredientId()))
                                .isZero();
                    }
                    return null;
                });
        assertThat(tx.execute(s -> service.get(owner, i.ingredientId())).avgCost())
                .isEqualByComparingTo("0");
    }

    @Test
    void changedPayloadAndSecondInitializationAreRejected() {
        var i = create();
        var key = UUID.randomUUID();
        tx.execute(
                s ->
                        service.opening(
                                owner,
                                i.ingredientId(),
                                new Opening(key, BigDecimal.ONE, BigDecimal.ONE)));
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                service.opening(
                                                        owner,
                                                        i.ingredientId(),
                                                        new Opening(
                                                                key,
                                                                BigDecimal.TEN,
                                                                BigDecimal.ONE))))
                .hasMessageContaining("different content");
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                service.opening(
                                                        owner,
                                                        i.ingredientId(),
                                                        new Opening(
                                                                UUID.randomUUID(),
                                                                BigDecimal.ONE,
                                                                BigDecimal.ONE))))
                .hasMessageContaining("precede");
    }

    @Test
    void stockQueriesAreBranchScopedAndDoNotCreateBalanceRows() {
        var i = create();
        var query =
                new StockQueryService(
                        new InventoryRepository(jdbc), new StockQueryRepository(jdbc), 10000);
        var empty = tx.execute(s -> query.balance(owner, i.ingredientId()));
        assertThat(empty.tenantId()).isEqualTo(owner.tenantId());
        assertThat(empty.branchId()).isEqualTo(owner.branchId());
        assertThat(empty.quantity()).isEqualByComparingTo("0");
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from stock_balances where ingredient_id=?",
                                            Long.class,
                                            i.ingredientId()))
                            .isZero();
                    return null;
                });
        var receipt =
                tx.execute(
                        s ->
                                service.opening(
                                        owner,
                                        i.ingredientId(),
                                        new Opening(
                                                UUID.randomUUID(),
                                                new BigDecimal("3"),
                                                new BigDecimal("12.50"))));
        assertThat(receipt.tenantId()).isEqualTo(owner.tenantId());
        assertThat(receipt.branchId()).isEqualTo(owner.branchId());
        var retry =
                tx.execute(
                        s ->
                                service.opening(
                                        owner,
                                        i.ingredientId(),
                                        new Opening(
                                                receipt.confirmKey(),
                                                new BigDecimal("3"),
                                                new BigDecimal("12.50"))));
        assertThat(retry.receiptId()).isEqualTo(receipt.receiptId());
        assertThat(retry.tenantId()).isEqualTo(receipt.tenantId());
        assertThat(retry.branchId()).isEqualTo(receipt.branchId());
        assertThat(retry.quantity()).isEqualByComparingTo(receipt.quantity());
        assertThat(retry.unitCost()).isEqualByComparingTo(receipt.unitCost());
        var balance = tx.execute(s -> query.balance(owner, i.ingredientId()));
        assertThat(balance.quantity()).isEqualByComparingTo("3");
        assertThat(balance.stockValue()).isEqualByComparingTo("38");
        var card =
                tx.execute(
                        s ->
                                query.movements(
                                        owner, i.ingredientId(), "RECEIPT", null, null, 0, 20));
        assertThat(card.content().getFirst().tenantId()).isEqualTo(owner.tenantId());
        assertThat(card.content().getFirst().branchId()).isEqualTo(owner.branchId());
        var listed =
                tx.execute(s -> query.balances(owner, "", null, null, 0, 20)).content().getFirst();
        assertThat(listed.tenantId()).isEqualTo(owner.tenantId());
        assertThat(listed.branchId()).isEqualTo(owner.branchId());
        assertThat(card.totalElements()).isEqualTo(1);
        assertThat(card.content().getFirst().refId()).isEqualTo(receipt.receiptId());
        assertThat(card.content().getFirst().sourceDocumentId()).isEqualTo(receipt.receiptId());
        assertThat(card.content().getFirst().balanceAfter()).isEqualByComparingTo("3");
        var otherBranch =
                new InventoryIdentity(owner.tenantId(), UUID.randomUUID(), owner.userId(), "OWNER");
        assertThat(tx.execute(s -> query.balance(otherBranch, i.ingredientId())).quantity())
                .isEqualByComparingTo("0");
        assertThat(
                        tx.execute(
                                        s ->
                                                query.movements(
                                                        otherBranch,
                                                        i.ingredientId(),
                                                        null,
                                                        null,
                                                        null,
                                                        0,
                                                        20))
                                .totalElements())
                .isZero();
        var otherTenant =
                new InventoryIdentity(UUID.randomUUID(), owner.branchId(), owner.userId(), "OWNER");
        assertThatThrownBy(() -> tx.execute(s -> query.balance(otherTenant, i.ingredientId())))
                .hasMessageContaining("not found");
    }

    @Test
    void stockCardUsesHalfOpenTimeRangeAndPreservesBigint() {
        var i = create();
        var query =
                new StockQueryService(
                        new InventoryRepository(jdbc), new StockQueryRepository(jdbc), 10000);
        adminJdbc.execute(
                "ALTER SEQUENCE "
                        + schema
                        + ".stock_movements_movement_id_seq RESTART WITH 9007199254740993");
        tx.execute(
                s ->
                        service.opening(
                                owner,
                                i.ingredientId(),
                                new Opening(UUID.randomUUID(), BigDecimal.ONE, BigDecimal.ONE)));
        var row =
                tx.execute(s -> query.movements(owner, i.ingredientId(), null, null, null, 0, 20))
                        .content()
                        .getFirst();
        assertThat(row.movementId()).isEqualTo("9007199254740993");
        assertThat(
                        tx.execute(
                                        s ->
                                                query.movements(
                                                        owner,
                                                        i.ingredientId(),
                                                        null,
                                                        row.createdAt(),
                                                        row.createdAt().plusSeconds(1),
                                                        0,
                                                        20))
                                .totalElements())
                .isEqualTo(1);
        assertThat(
                        tx.execute(
                                        s ->
                                                query.movements(
                                                        owner,
                                                        i.ingredientId(),
                                                        null,
                                                        row.createdAt().minusSeconds(1),
                                                        row.createdAt(),
                                                        0,
                                                        20))
                                .totalElements())
                .isZero();
    }

    @Test
    void unifiedSearchPreservesScopePagingAndBarcodePriority() {
        var item = tx.execute(s -> service.create(owner, new CreateIngredient(
                "MINT", "Bạc hà Đà Lạt", "g", null, null, BigDecimal.ZERO, List.of(), false)));
        var repo = new InventoryRepository(jdbc);
        var lookup = new IngredientLookupService(repo);
        var query = new StockQueryService(repo, new StockQueryRepository(jdbc), 10000);
        tx.executeWithoutResult(s -> lookup.barcode(owner, item.ingredientId(), "00123456"));
        tx.execute(s -> service.create(owner, new CreateIngredient(
                "OTHER", "A 00123456", "g", null, null, BigDecimal.ZERO, List.of(), false)));
        for (String term : List.of("bac ha da lat", "BẠC HÀ", "mint", "00123456")) {
            var page = tx.execute(s -> service.list(owner, term, true, 0, 1));
            assertThat(page.content().getFirst().ingredientId()).isEqualTo(item.ingredientId());
            assertThat(tx.execute(s -> query.balances(owner, term, true, null, 0, 1))
                    .content().getFirst().ingredientId()).isEqualTo(item.ingredientId());
            assertThat(tx.execute(s -> service.list(owner, term, false, 0, 1)).content()).isEmpty();
        }
        assertThat(tx.execute(s -> service.list(owner, "00123456", null, 1, 1)).totalElements()).isEqualTo(2);
        var foreign = new InventoryIdentity(UUID.randomUUID(), owner.branchId(), owner.userId(), "OWNER");
        assertThat(tx.execute(s -> service.list(foreign, "mint", null, 0, 20)).content()).isEmpty();
    }

    @Test
    void stockListingSearchThresholdAndExportHaveNoSideEffects() {
        var i = create();
        var query =
                new StockQueryService(
                        new InventoryRepository(jdbc), new StockQueryRepository(jdbc), 10000);
        tx.execute(
                s -> {
                    service.patch(
                            owner,
                            i.ingredientId(),
                            InventoryService.etag(service.get(owner, i.ingredientId())),
                            new PatchIngredient(null, new BigDecimal("5"), null, false));
                    return null;
                });
        var page = tx.execute(s -> query.balances(owner, i.ingredientCode(), true, true, 0, 20));
        assertThat(page.totalElements()).isEqualTo(1);
        assertThat(page.content().getFirst().belowMin()).isTrue();
        var data = tx.execute(s -> query.exportBalances(owner, i.ingredientCode(), true, true));
        assertThat(data.length).isGreaterThan(100);
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from stock_movements where ingredient_id=?",
                                            Long.class,
                                            i.ingredientId()))
                            .isZero();
                    return null;
                });
    }

    PurchaseService purchases() {
        return new PurchaseService(new InventoryRepository(jdbc), new PurchaseRepository(jdbc));
    }

    PurchaseModels.DraftInput input(
            UUID ingredient, String quantity, String price, String mode, UUID supplier) {
        return new PurchaseModels.DraftInput(
                supplier,
                mode,
                mode.equals("PAID") ? "CASH" : null,
                List.of(
                        new PurchaseModels.LineInput(
                                ingredient,
                                "Tea",
                                "g",
                                new BigDecimal(quantity),
                                new BigDecimal(price),
                                new BigDecimal(price).signum() == 0 ? "Gift" : null)));
    }

    PurchaseModels.Receipt confirm(
            PurchaseService p, PurchaseModels.Receipt draft, boolean approved) {
        var quote = tx.execute(s -> p.quote(owner, draft.receiptId()));
        return tx.execute(
                s ->
                        p.confirm(
                                owner,
                                draft.receiptId(),
                                PurchaseService.etag(draft),
                                new PurchaseModels.Confirm(UUID.randomUUID(), true, null),
                                quote.fingerprint(),
                                approved));
    }

    @Test
    void receiptAliasIsSuggestedOnlyAfterConfirmationInItsBranch() {
        var item = create();
        var p = purchases();
        var lookup = new IngredientLookupService(new InventoryRepository(jdbc));
        var line = new PurchaseModels.LineInput(item.ingredientId(), "Market alias 938", "g",
                BigDecimal.TEN, BigDecimal.TEN, null);
        var draft = tx.execute(s -> p.create(owner, UUID.randomUUID(),
                new PurchaseModels.DraftInput(null, "PAID", "CASH", List.of(line))));
        assertThat(tx.execute(s -> lookup.lookup(owner, "market alias 938")).size()).isZero();
        confirm(p, draft, false);
        var other = new InventoryIdentity(owner.tenantId(), UUID.randomUUID(), owner.userId(), "OWNER");
        assertThat(tx.execute(s -> service.list(owner, "market alias 938", null, 0, 20))
                .content().getFirst().ingredientId()).isEqualTo(item.ingredientId());
        assertThat(tx.execute(s -> service.list(other, "market alias 938", null, 0, 20)).content()).isEmpty();
        assertThat(tx.execute(s -> lookup.lookup(owner, "market alias 938")).getFirst().ingredientId())
                .isEqualTo(item.ingredientId());
    }

    @Test
    void manualReceiptDraftDoesNotMutateStockAndConfirmationIsIdempotent() {
        var i = create();
        var p = purchases();
        UUID key = UUID.randomUUID();
        var data = input(i.ingredientId(), "10", "10", "PAID", null);
        var draft = tx.execute(s -> p.create(owner, key, data));
        assertThat(tx.execute(s -> p.create(owner, key, data)).receiptId())
                .isEqualTo(draft.receiptId());
        assertThat(tx.execute(s -> service.get(owner, i.ingredientId())).avgCost())
                .isEqualByComparingTo("0");
        var done = confirm(p, draft, false);
        assertThat(done.totalAmount()).isEqualByComparingTo("100");
        assertThat(done.financialStatus()).isEqualTo("PENDING");
        var again =
                tx.execute(
                        s ->
                                p.confirm(
                                        owner,
                                        done.receiptId(),
                                        PurchaseService.etag(draft),
                                        new PurchaseModels.Confirm(done.confirmKey(), true, null),
                                        null,
                                        false));
        assertThat(again.receiptId()).isEqualTo(done.receiptId());
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from inventory_receipt_outbox where receipt_id=?",
                                            Long.class,
                                            done.receiptId()))
                            .isEqualTo(1);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select quantity from stock_balances where ingredient_id=?",
                                            BigDecimal.class,
                                            i.ingredientId()))
                            .isEqualByComparingTo("10");
                    return null;
                });
    }

    @Test
    void confirmedReceiptRejectsDirectLineInsertionAndReparenting() {
        var i = create();
        var p = purchases();
        var done =
                confirm(
                        p,
                        tx.execute(
                                s ->
                                        p.create(
                                                owner,
                                                UUID.randomUUID(),
                                                input(i.ingredientId(), "1", "10", "PAID", null))),
                        false);
        var draft =
                tx.execute(
                        s ->
                                p.create(
                                        owner,
                                        UUID.randomUUID(),
                                        input(i.ingredientId(), "1", "10", "PAID", null)));
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            new InventoryRepository(jdbc).scope(owner);
                                            jdbc.update(
                                                    "insert into purchase_receipt_lines(line_id,tenant_id,branch_id,receipt_id,position,"
                                                            + "ingredient_id,raw_name,purchase_unit,quantity,unit_price) "
                                                            + "values (?,?,?,?,1,?,'Tea','g',1,"
                                                            + "10)",
                                                    UUID.randomUUID(),
                                                    owner.tenantId(),
                                                    owner.branchId(),
                                                    done.receiptId(),
                                                    i.ingredientId());
                                            return null;
                                        }))
                .hasMessageContaining("Confirmed receipt line is immutable");
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            new InventoryRepository(jdbc).scope(owner);
                                            jdbc.update(
                                                    "update purchase_receipt_lines set receipt_id=?,position=1 where line_id=?",
                                                    done.receiptId(),
                                                    draft.lines().getFirst().lineId());
                                            return null;
                                        }))
                .hasMessageContaining("Confirmed receipt line is immutable");
        assertThat(tx.execute(s -> p.get(owner, done.receiptId())).lines()).hasSize(1);
    }

    @Test
    void freeReceiptAddsQuantityAndLowersWeightedAverageWithoutExpense() {
        var i = create();
        var p = purchases();
        confirm(
                p,
                tx.execute(
                        s ->
                                p.create(
                                        owner,
                                        UUID.randomUUID(),
                                        input(i.ingredientId(), "10", "10", "PAID", null))),
                false);
        var gift =
                confirm(
                        p,
                        tx.execute(
                                s ->
                                        p.create(
                                                owner,
                                                UUID.randomUUID(),
                                                input(i.ingredientId(), "10", "0", "PAID", null))),
                        false);
        assertThat(gift.financialStatus()).isEqualTo("NOT_REQUIRED");
        assertThat(tx.execute(s -> service.get(owner, i.ingredientId())).avgCost())
                .isEqualByComparingTo("5");
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from inventory_receipt_outbox where receipt_id=?",
                                            Long.class,
                                            gift.receiptId()))
                            .isZero();
                    return null;
                });
        var next =
                tx.execute(
                        s ->
                                p.create(
                                        owner,
                                        UUID.randomUUID(),
                                        input(i.ingredientId(), "10", "10", "PAID", null)));
        assertThat(tx.execute(s -> p.quote(owner, next.receiptId())).warnings()).isEmpty();
    }

    @Test
    void receiptWarningsRequireAcknowledgementAndScopedApprovalAboveFiftyPercent() {
        var i = create();
        var p = purchases();
        confirm(
                p,
                tx.execute(
                        s ->
                                p.create(
                                        owner,
                                        UUID.randomUUID(),
                                        input(i.ingredientId(), "10", "10", "PAID", null))),
                false);
        var draft =
                tx.execute(
                        s ->
                                p.create(
                                        owner,
                                        UUID.randomUUID(),
                                        input(i.ingredientId(), "1", "13", "PAID", null)));
        var quote = tx.execute(s -> p.quote(owner, draft.receiptId()));
        assertThat(quote.warnings()).hasSize(1);
        assertThat(quote.warnings().getFirst().approvalRequired()).isFalse();
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                p.confirm(
                                                        owner,
                                                        draft.receiptId(),
                                                        PurchaseService.etag(draft),
                                                        new PurchaseModels.Confirm(
                                                                UUID.randomUUID(), false, null),
                                                        quote.fingerprint(),
                                                        false)))
                .hasMessageContaining("acknowledgement");
        var high =
                tx.execute(
                        s ->
                                p.create(
                                        owner,
                                        UUID.randomUUID(),
                                        input(i.ingredientId(), "1", "16", "PAID", null)));
        var highQuote = tx.execute(s -> p.quote(owner, high.receiptId()));
        assertThat(highQuote.warnings().getFirst().approvalRequired()).isTrue();
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                p.confirm(
                                                        owner,
                                                        high.receiptId(),
                                                        PurchaseService.etag(high),
                                                        new PurchaseModels.Confirm(
                                                                UUID.randomUUID(), true, null),
                                                        highQuote.fingerprint(),
                                                        false)))
                .hasMessageContaining("PIN approval");
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                p.confirm(
                                                        owner,
                                                        high.receiptId(),
                                                        PurchaseService.etag(high),
                                                        new PurchaseModels.Confirm(
                                                                UUID.randomUUID(), true, null),
                                                        highQuote.fingerprint(),
                                                        true,
                                                        Instant.now().minusSeconds(1))))
                .hasMessageContaining("expired");
    }

    @Test
    void staleQuoteAndCrossBranchReceiptCannotBeConfirmed() {
        var i = create();
        var p = purchases();
        var draft =
                tx.execute(
                        s ->
                                p.create(
                                        owner,
                                        UUID.randomUUID(),
                                        input(i.ingredientId(), "1", "10", "PAID", null)));
        var quote = tx.execute(s -> p.quote(owner, draft.receiptId()));
        confirm(
                p,
                tx.execute(
                        s ->
                                p.create(
                                        owner,
                                        UUID.randomUUID(),
                                        input(i.ingredientId(), "1", "11", "PAID", null))),
                false);
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                p.confirm(
                                                        owner,
                                                        draft.receiptId(),
                                                        PurchaseService.etag(draft),
                                                        new PurchaseModels.Confirm(
                                                                UUID.randomUUID(), true, null),
                                                        quote.fingerprint(),
                                                        true)))
                .hasMessageContaining("baseline");
        var other =
                new InventoryIdentity(owner.tenantId(), UUID.randomUUID(), owner.userId(), "OWNER");
        assertThatThrownBy(() -> tx.execute(s -> p.get(other, draft.receiptId())))
                .hasMessageContaining("not found");
    }

    @Test
    void debtReceiptAndAdjustmentPreserveOriginalAndRevalueLaterReceipts() {
        var i = create();
        var p = purchases();
        var supplier =
                tx.execute(
                        s ->
                                p.supplier(
                                        owner,
                                        new PurchaseModels.SupplierInput("Supplier", null, null)));
        var original =
                confirm(
                        p,
                        tx.execute(
                                s ->
                                        p.create(
                                                owner,
                                                UUID.randomUUID(),
                                                input(
                                                        i.ingredientId(),
                                                        "10",
                                                        "10",
                                                        "DEBT",
                                                        supplier.supplierId()))),
                        false);
        var later =
                confirm(
                        p,
                        tx.execute(
                                s ->
                                        p.create(
                                                owner,
                                                UUID.randomUUID(),
                                                input(
                                                        i.ingredientId(),
                                                        "10",
                                                        "20",
                                                        "DEBT",
                                                        supplier.supplierId()))),
                        true);
        var replacement =
                tx.execute(
                        s ->
                                p.create(
                                        owner,
                                        UUID.randomUUID(),
                                        input(
                                                i.ingredientId(),
                                                "10",
                                                "15",
                                                "DEBT",
                                                supplier.supplierId())));
        var adjustment =
                new ReceiptAdjustmentService(
                        new InventoryRepository(jdbc), new PurchaseRepository(jdbc), p);
        var request =
                new ReceiptAdjustmentService.Input(
                        replacement.receiptId(),
                        UUID.randomUUID(),
                        "Correct original price",
                        UUID.randomUUID(),
                        null,
                        true);
        String fingerprint =
                tx.execute(
                        s ->
                                adjustment.fingerprint(
                                        owner,
                                        original.receiptId(),
                                        replacement.receiptId(),
                                        request.reason()));
        var quote = tx.execute(s -> p.quote(owner, replacement.receiptId()));
        var done =
                tx.execute(
                        s ->
                                adjustment.adjust(
                                        owner,
                                        original.receiptId(),
                                        request,
                                        fingerprint,
                                        quote.fingerprint(),
                                        true));
        assertThat(done.originalReceiptId()).isEqualTo(original.receiptId());
        assertThat(tx.execute(s -> service.get(owner, i.ingredientId())).avgCost())
                .isEqualByComparingTo("17.50");
        assertThat(
                        tx.execute(s -> p.get(owner, original.receiptId()))
                                .lines()
                                .getFirst()
                                .unitPrice())
                .isEqualByComparingTo("10");
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select quantity from stock_balances where ingredient_id=?",
                                            BigDecimal.class,
                                            i.ingredientId()))
                            .isEqualByComparingTo("20");
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from inventory_valuation_adjustments where adjustment_id=?",
                                            Long.class,
                                            done.adjustmentId()))
                            .isGreaterThan(0);
                    return null;
                });
        assertThat(
                        tx.execute(s -> adjustment.existing(owner, original.receiptId(), request))
                                .adjustmentId())
                .isEqualTo(done.adjustmentId());
    }

    @Test
    void paidReceiptAdjustmentFailsBeforeChangingAnyStock() {
        var i = create();
        var p = purchases();
        var original =
                confirm(
                        p,
                        tx.execute(
                                s ->
                                        p.create(
                                                owner,
                                                UUID.randomUUID(),
                                                input(i.ingredientId(), "10", "10", "PAID", null))),
                        false);
        var replacement =
                tx.execute(
                        s ->
                                p.create(
                                        owner,
                                        UUID.randomUUID(),
                                        input(i.ingredientId(), "10", "11", "PAID", null)));
        var adjustment =
                new ReceiptAdjustmentService(
                        new InventoryRepository(jdbc), new PurchaseRepository(jdbc), p);
        var request =
                new ReceiptAdjustmentService.Input(
                        replacement.receiptId(),
                        UUID.randomUUID(),
                        "Correction",
                        UUID.randomUUID(),
                        null,
                        true);
        var fp =
                tx.execute(
                        s ->
                                adjustment.fingerprint(
                                        owner,
                                        original.receiptId(),
                                        replacement.receiptId(),
                                        request.reason()));
        var quote = tx.execute(s -> p.quote(owner, replacement.receiptId()));
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                adjustment.adjust(
                                                        owner,
                                                        original.receiptId(),
                                                        request,
                                                        fp,
                                                        quote.fingerprint(),
                                                        true)))
                .hasMessageContaining("financial reconciliation");
        assertThat(tx.execute(s -> p.get(owner, replacement.receiptId())).status())
                .isEqualTo("DRAFT");
    }

    @Test
    void receiptImageAndBarcodeAreScopedAndRollbackDoesNotLeaveFiles(
            @org.junit.jupiter.api.io.TempDir Path directory) {
        var i = create();
        var lookup = new IngredientLookupService(new InventoryRepository(jdbc));
        tx.execute(
                s -> {
                    lookup.barcode(owner, i.ingredientId(), "0123456789");
                    return null;
                });
        for (String roleName : List.of("CASHIER", "WAITER")) {
            var staff = new InventoryIdentity(owner.tenantId(), owner.branchId(), UUID.randomUUID(), roleName);
            var found = tx.execute(s -> lookup.usage(staff, i.ingredientCode()));
            assertThat(found).hasSize(1);
            assertThat(found.getFirst().ingredientId()).isEqualTo(i.ingredientId());
            assertThat(found.getFirst().baseUnit()).isEqualTo(i.baseUnit());
            assertThatThrownBy(() -> tx.execute(s -> lookup.lookup(staff, i.name())))
                    .isInstanceOf(InventoryException.class);
        }
        var foreignWaiter = new InventoryIdentity(UUID.randomUUID(), owner.branchId(), UUID.randomUUID(), "WAITER");
        assertThat(tx.execute(s -> lookup.usage(foreignWaiter, i.ingredientCode())).size()).isZero();
        var kitchen = new InventoryIdentity(owner.tenantId(), owner.branchId(), UUID.randomUUID(), "KITCHEN");
        assertThatThrownBy(() -> tx.execute(s -> lookup.usage(kitchen, i.name())))
                .isInstanceOf(InventoryException.class);
        var matches = tx.execute(s -> lookup.lookup(owner, "0123456789"));
        assertThat(matches).hasSize(1);
        var files =
                new ReceiptAttachmentService(new InventoryRepository(jdbc), directory.toString());
        byte[] png =
                Base64.getDecoder()
                        .decode(
                                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aF1sAAAAASUVORK5CYII=");
        var upload = new MockMultipartFile("file", "invoice.png", "image/png", png);
        var attachment = tx.execute(s -> files.upload(owner, upload));
        assertThat(directory.resolve(owner.tenantId().toString()).resolve(attachment.attachmentId() + ".bin"))
                .hasBinaryContent(png);
        var foreign = new InventoryIdentity(UUID.randomUUID(), owner.branchId(), owner.userId(), "OWNER");
        assertThatThrownBy(() -> tx.execute(s -> files.download(foreign, attachment.attachmentId())))
                .isInstanceOfSatisfying(InventoryException.class, failure -> assertThat(failure.status()).isEqualTo(404));
        assertThat(tx.execute(s -> files.download(owner, attachment.attachmentId())).content())
                .isEqualTo(png);
        var other =
                new InventoryIdentity(owner.tenantId(), UUID.randomUUID(), owner.userId(), "OWNER");
        assertThatThrownBy(() -> tx.execute(s -> files.download(other, attachment.attachmentId())))
                .hasMessageContaining("not found");
        var p = purchases();
        var draft =
                tx.execute(
                        s ->
                                p.create(
                                        owner,
                                        UUID.randomUUID(),
                                        new PurchaseModels.DraftInput(
                                                null,
                                                "PAID",
                                                "CASH",
                                                input(i.ingredientId(), "1", "1", "PAID", null)
                                                        .lines(),
                                                attachment.invoiceImageUrl())));
        assertThat(draft.invoiceImageUrl()).isEqualTo(attachment.invoiceImageUrl());
        var copied = tx.execute(s -> p.copy(owner, draft.receiptId(), UUID.randomUUID()));
        assertThat(copied.invoiceImageUrl()).isNull();
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            files.upload(owner, upload);
                                            throw new IllegalStateException("rollback");
                                        }))
                .isInstanceOf(IllegalStateException.class);
        try (var paths = Files.list(directory.resolve(owner.tenantId().toString()))) {
            assertThat(paths.count()).isEqualTo(1);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void draftVersionCopyAndUnknownUnitsProtectStock() {
        var i = create();
        var p = purchases();
        var draft =
                tx.execute(
                        s ->
                                p.create(
                                        owner,
                                        UUID.randomUUID(),
                                        input(i.ingredientId(), "1", "1", "PAID", null)));
        var edited =
                tx.execute(
                        s ->
                                p.replace(
                                        owner,
                                        draft.receiptId(),
                                        PurchaseService.etag(draft),
                                        input(i.ingredientId(), "2", "2", "PAID", null)));
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                p.replace(
                                                        owner,
                                                        draft.receiptId(),
                                                        PurchaseService.etag(draft),
                                                        input(
                                                                i.ingredientId(),
                                                                "3",
                                                                "3",
                                                                "PAID",
                                                                null))))
                .hasMessageContaining("changed");
        var copy = tx.execute(s -> p.copy(owner, edited.receiptId(), UUID.randomUUID()));
        assertThat(copy.receiptId()).isNotEqualTo(draft.receiptId());
        assertThat(copy.status()).isEqualTo("DRAFT");
        assertThat(copy.lines().getFirst().lineId())
                .isNotEqualTo(edited.lines().getFirst().lineId());
        var invalid =
                new PurchaseModels.DraftInput(
                        null,
                        "PAID",
                        "CASH",
                        List.of(
                                new PurchaseModels.LineInput(
                                        i.ingredientId(),
                                        "Tea",
                                        "unknown",
                                        BigDecimal.ONE,
                                        BigDecimal.ONE,
                                        null)));
        var bad = tx.execute(s -> p.create(owner, UUID.randomUUID(), invalid));
        assertThatThrownBy(() -> tx.execute(s -> p.quote(owner, bad.receiptId())))
                .hasMessageContaining("Unknown purchase unit");
    }

    @Test
    void confirmedOutboxIsRetriedWithoutChangingEventIdentity() throws Exception {
        var i = create();
        var p = purchases();
        var done =
                confirm(
                        p,
                        tx.execute(
                                s ->
                                        p.create(
                                                owner,
                                                UUID.randomUUID(),
                                                input(i.ingredientId(), "1", "10", "PAID", null))),
                        false);
        var target = new ReceiptOutbox(new InventoryRepository(jdbc));
        var proxy = new ProxyFactory(target);
        proxy.addAdvice(
                new TransactionInterceptor(
                        new DataSourceTransactionManager(runtime),
                        new org.springframework.transaction.annotation
                                .AnnotationTransactionAttributeSource()));
        var outbox = (ReceiptOutbox) proxy.getProxy();
        var requests = new ArrayList<String>();
        var accept = new AtomicBoolean(false);
        var server =
                com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/internal/receipt-expenses",
                exchange -> {
                    requests.add(
                            new String(
                                    exchange.getRequestBody().readAllBytes(),
                                    StandardCharsets.UTF_8));
                    byte[] body =
                            "{\"success\":true,\"code\":200}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(accept.get() ? 200 : 500, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
        server.start();
        try {
            var dispatcher =
                    new ReceiptOutboxDispatcher(
                            outbox,
                            "http://127.0.0.1:" + server.getAddress().getPort(),
                            "test-only-cashflow");
            assertThat(dispatcher.dispatch(owner)).isZero();
            tx.execute(
                    s -> {
                        new InventoryRepository(jdbc).scope(owner);
                        jdbc.update(
                                "update inventory_receipt_outbox set next_attempt_at=CURRENT_TIMESTAMP where receipt_id=?",
                                done.receiptId());
                        return null;
                    });
            accept.set(true);
            assertThat(dispatcher.dispatch(owner)).isEqualTo(1);
            assertThat(requests).hasSize(2);
            assertThat(requests.get(0)).isEqualTo(requests.get(1));
            assertThat(tx.execute(s -> p.get(owner, done.receiptId())).financialStatus())
                    .isEqualTo("DELIVERED");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void migrationUpgradePreservesExistingV1OpeningHistory() {
        String legacy = "inv_upgrade_" + UUID.randomUUID().toString().replace("-", "");
        try {
            Flyway.configure()
                    .dataSource(admin)
                    .schemas(legacy)
                    .defaultSchema(legacy)
                    .locations("classpath:db/migration")
                    .target("1")
                    .load()
                    .migrate();
            UUID tenant = UUID.randomUUID(),
                    branch = UUID.randomUUID(),
                    ingredient = UUID.randomUUID(),
                    receipt = UUID.randomUUID(),
                    user = UUID.randomUUID();
            adminJdbc.update(
                    "insert into "
                            + legacy
                            + ".ingredients(ingredient_id,tenant_id,ingredient_code,name,base_unit,min_stock,avg_cost,"
                            + "cost_quantity) values (?,?,?,'Legacy Tea','g',0,5,10)",
                    ingredient,
                    tenant,
                    "LEGACY");
            adminJdbc.update(
                    "insert into "
                            + legacy
                            + ".stock_receipts(receipt_id,tenant_id,branch_id,ingredient_id,source,quantity,unit_cost,"
                            + "confirm_key,confirmed_by) values (?,?,?,?,'OPENING',10,5,?,?)",
                    receipt,
                    tenant,
                    branch,
                    ingredient,
                    UUID.randomUUID(),
                    user);
            adminJdbc.update(
                    "insert into "
                            + legacy
                            + ".stock_balances(tenant_id,branch_id,ingredient_id,quantity) values (?,?,?,10)",
                    tenant,
                    branch,
                    ingredient);
            adminJdbc.update(
                    "insert into "
                            + legacy
                            + ".stock_movements(tenant_id,branch_id,ingredient_id,qty_change,balance_after,reason,ref_id,"
                            + "cost_at_moment,created_by) values (?,?,?,10,10,'RECEIPT',?,5,?)",
                    tenant,
                    branch,
                    ingredient,
                    receipt,
                    user);
            Flyway.configure()
                    .dataSource(admin)
                    .schemas(legacy)
                    .defaultSchema(legacy)
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();
            assertThat(
                            adminJdbc.queryForObject(
                                    "select ref_type from "
                                            + legacy
                                            + ".stock_movements where ref_id=?",
                                    String.class,
                                    receipt))
                    .isEqualTo("STOCK_RECEIPT");
            assertThat(
                            adminJdbc.queryForObject(
                                    "select cost_at_moment from "
                                            + legacy
                                            + ".stock_movements where ref_id=?",
                                    BigDecimal.class,
                                    receipt))
                    .isEqualByComparingTo("5");
            assertThat(
                            adminJdbc.queryForObject(
                                    "select quantity from "
                                            + legacy
                                            + ".stock_balances where ingredient_id=?",
                                    BigDecimal.class,
                                    ingredient))
                    .isEqualByComparingTo("10");
            assertThat(
                            adminJdbc.queryForObject(
                                    "select count(*) from "
                                            + legacy
                                            + ".inventory_ingredient_stock_history where tenant_id=? and ingredient_id=?",
                                    Long.class,
                                    tenant,
                                    ingredient))
                    .isEqualTo(1);
            assertThat(
                            adminJdbc.queryForObject(
                                    "select count(*) from "
                                            + legacy
                                            + ".inventory_quantity_policy_definitions",
                                    Long.class))
                    .isZero();
        } finally {
            adminJdbc.execute("DROP SCHEMA IF EXISTS " + legacy + " CASCADE");
        }
    }

    QuantityPolicyService policies() {
        return new QuantityPolicyService(new InventoryRepository(jdbc));
    }

    QuantityPolicyModels.Proposal policyInput(
            UUID ingredient, String n, String d, QuantityPolicyModels.UsageRule rule) {
        return new QuantityPolicyModels.Proposal(
                ingredient,
                "g",
                new ConsumptionEffectPlanner.Rational(n, d),
                "HALF_UP",
                rule,
                Instant.parse("2035-01-01T00:00:00Z"),
                "Explicit QA policy proposal");
    }

    QuantityPolicyModels.View submittedPolicy(Ingredient i) {
        var p = policies();
        var draft =
                tx.execute(
                                s ->
                                        p.create(
                                                owner,
                                                UUID.randomUUID().toString(),
                                                policyInput(
                                                        i.ingredientId(),
                                                        "1",
                                                        "1000",
                                                        QuantityPolicyModels.UsageRule.DIVISIBLE)))
                        .policy();
        return tx.execute(
                        s ->
                                p.submit(
                                        owner,
                                        draft.proposalId(),
                                        "\"0\"",
                                        UUID.randomUUID().toString()))
                .policy();
    }

    @Test
    void quantityPolicyInitialSelfApprovalIsDurableAndDoesNotPostStock() {
        var ingredient = create();
        var p = policies();
        String key = UUID.randomUUID().toString();
        var input =
                policyInput(
                        ingredient.ingredientId(),
                        "1",
                        "1000",
                        QuantityPolicyModels.UsageRule.DIVISIBLE);
        var first = tx.execute(s -> p.create(owner, key, input));
        var draft = first.policy();
        assertThat(first.replayed()).isFalse();
        assertThat(draft.quantum()).isEqualTo(input.quantum());
        var submitted =
                tx.execute(s -> p.submit(owner, draft.proposalId(), "\"0\"", "submit-" + key))
                        .policy();
        var approval =
                new QuantityPolicyModels.Approval(
                        submitted.contentHash(), "Owner approved explicit fixture");
        var result =
                tx.execute(
                        s ->
                                p.approve(
                                        owner,
                                        draft.proposalId(),
                                        "\"1\"",
                                        "approve-" + key,
                                        approval));
        assertThat(result.policy().status()).isEqualTo("APPROVED");
        assertThat(result.policy().approvedBy()).isEqualTo(owner.userId());
        assertThat(
                        tx.execute(
                                        s ->
                                                p.approve(
                                                        owner,
                                                        draft.proposalId(),
                                                        "\"1\"",
                                                        "approve-" + key,
                                                        approval))
                                .replayed())
                .isTrue();
        assertThat(tx.execute(s -> p.create(owner, key, input)).policy().status())
                .isEqualTo("DRAFT");
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from stock_movements where tenant_id=?",
                                            Long.class,
                                            owner.tenantId()))
                            .isZero();
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from inventory_quantity_policy_audit where proposal_id=?",
                                            Long.class,
                                            draft.proposalId()))
                            .isEqualTo(3);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from inventory_quantity_policy_definitions where ingredient_id=?",
                                            Long.class,
                                            ingredient.ingredientId()))
                            .isEqualTo(1);
                    return null;
                });
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                p.create(
                                                        owner,
                                                        key,
                                                        policyInput(
                                                                ingredient.ingredientId(),
                                                                "1",
                                                                "500",
                                                                com.bf.inventory.policy
                                                                        .QuantityPolicyModels
                                                                        .UsageRule.DIVISIBLE))))
                .isInstanceOf(InventoryException.class);
    }

    @Test
    void quantityPolicySeesStockHistoryAcrossBranchesAndRequiresIndependentOwner() {
        var i = create();
        var submitted = submittedPolicy(i);
        var p = policies();
        var branchB =
                new InventoryIdentity(owner.tenantId(), UUID.randomUUID(), owner.userId(), "OWNER");
        tx.execute(
                s ->
                        service.opening(
                                branchB,
                                i.ingredientId(),
                                new Opening(UUID.randomUUID(), BigDecimal.ONE, BigDecimal.ONE)));
        var input = new QuantityPolicyModels.Approval(submitted.contentHash(), "Reviewed");
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                p.approve(
                                                        owner,
                                                        submitted.proposalId(),
                                                        "\"1\"",
                                                        "self",
                                                        input)))
                .isInstanceOf(InventoryException.class)
                .hasMessageContaining("rejected");
        var checker =
                new InventoryIdentity(
                        owner.tenantId(), owner.branchId(), UUID.randomUUID(), "OWNER");
        assertThat(
                        tx.execute(
                                        s ->
                                                p.approve(
                                                        checker,
                                                        submitted.proposalId(),
                                                        "\"1\"",
                                                        "checker",
                                                        input))
                                .policy()
                                .approvedBy())
                .isEqualTo(checker.userId());
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            new InventoryRepository(jdbc).scope(owner);
                                            jdbc.update(
                                                    "update inventory_quantity_policy_definitions set approved_by=? where ingredient_id=?",
                                                    owner.userId(),
                                                    i.ingredientId());
                                            return null;
                                        }))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            new InventoryRepository(jdbc).scope(owner);
                                            jdbc.update(
                                                    "delete from inventory_ingredient_stock_history where ingredient_id=?",
                                                    i.ingredientId());
                                            return null;
                                        }))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void quantityPolicyManagerCanProposeButCannotApproveAndOtherRolesCannotWrite() {
        var i = create();
        var p = policies();
        var manager =
                new InventoryIdentity(
                        owner.tenantId(), owner.branchId(), UUID.randomUUID(), "MANAGER");
        var draft =
                tx.execute(
                                s ->
                                        p.create(
                                                manager,
                                                "create",
                                                policyInput(
                                                        i.ingredientId(),
                                                        "1",
                                                        "1",
                                                        QuantityPolicyModels.UsageRule
                                                                .WHOLE_STOCK_UNIT)))
                        .policy();
        var submitted =
                tx.execute(s -> p.submit(manager, draft.proposalId(), "\"0\"", "submit")).policy();
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                p.approve(
                                                        manager,
                                                        submitted.proposalId(),
                                                        "\"1\"",
                                                        "approve",
                                                        new com.bf.inventory.policy
                                                                .QuantityPolicyModels.Approval(
                                                                submitted.contentHash(),
                                                                "not delegated"))))
                .isInstanceOf(InventoryException.class);
        for (String role :
                List.of("CASHIER", "WAITER", "KITCHEN", "STOREKEEPER", "RECIPE", "ORDER")) {
            var denied =
                    new InventoryIdentity(owner.tenantId(), owner.branchId(), owner.userId(), role);
            assertThatThrownBy(
                            () ->
                                    tx.execute(
                                            s ->
                                                    p.create(
                                                            denied,
                                                            "denied",
                                                            policyInput(
                                                                    i.ingredientId(),
                                                                    "1",
                                                                    "1",
                                                                    com.bf.inventory.policy
                                                                            .QuantityPolicyModels
                                                                            .UsageRule
                                                                            .WHOLE_STOCK_UNIT))))
                    .isInstanceOf(InventoryException.class);
        }
    }

    @Test
    void quantityPolicyRejectsNonRepresentableAndFractionalWholeQuantum() {
        var i = create();
        var p = policies();
        for (String[] q :
                List.of(
                        new String[] {"1", "10000"},
                        new String[] {"0", "1"},
                        new String[] {"-1", "1"})) {
            assertThatThrownBy(
                            () ->
                                    tx.execute(
                                            s ->
                                                    p.create(
                                                            owner,
                                                            UUID.randomUUID().toString(),
                                                            policyInput(
                                                                    i.ingredientId(),
                                                                    q[0],
                                                                    q[1],
                                                                    com.bf.inventory.policy
                                                                            .QuantityPolicyModels
                                                                            .UsageRule.DIVISIBLE))))
                    .isInstanceOf(InventoryException.class);
        }
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                p.create(
                                                        owner,
                                                        "whole",
                                                        policyInput(
                                                                i.ingredientId(),
                                                                "1",
                                                                "2",
                                                                com.bf.inventory.policy
                                                                        .QuantityPolicyModels
                                                                        .UsageRule
                                                                        .WHOLE_STOCK_UNIT))))
                .isInstanceOf(InventoryException.class);
    }

    @Test
    void quantityPolicyNoSelfApprovalForSecondPolicyEvenWithoutMovements() {
        var i = create();
        var p = policies();
        var one = submittedPolicy(i);
        tx.execute(
                s ->
                        p.approve(
                                owner,
                                one.proposalId(),
                                "\"1\"",
                                "first",
                                new QuantityPolicyModels.Approval(one.contentHash(), "First")));
        var two = submittedPolicy(i);
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                p.approve(
                                                        owner,
                                                        two.proposalId(),
                                                        "\"1\"",
                                                        "second",
                                                        new com.bf.inventory.policy
                                                                .QuantityPolicyModels.Approval(
                                                                two.contentHash(), "Second"))))
                .isInstanceOf(InventoryException.class);
    }

    @Test
    void quantityPolicyScopeAndImmutableContentAreDatabaseEnforced() {
        var i = create();
        var p = policies();
        var v = submittedPolicy(i);
        var other =
                new InventoryIdentity(owner.tenantId(), UUID.randomUUID(), owner.userId(), "OWNER");
        assertThatThrownBy(() -> tx.execute(s -> p.get(other, v.proposalId())))
                .isInstanceOf(InventoryException.class);
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            new InventoryRepository(jdbc).scope(owner);
                                            jdbc.update(
                                                    "update inventory_quantity_policy_proposals set stock_unit='kg' where proposal_id=?",
                                                    v.proposalId());
                                            return null;
                                        }))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            new InventoryRepository(jdbc).scope(owner);
                                            jdbc.update(
                                                    "update inventory_quantity_policy_proposals set status='APPROVED',version=2 where "
                                                            + "proposal_id=?",
                                                    v.proposalId());
                                            return null;
                                        }))
                .isInstanceOf(DataAccessException.class);
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc)
                            .scope(
                                    new InventoryIdentity(
                                            UUID.randomUUID(),
                                            owner.branchId(),
                                            owner.userId(),
                                            "OWNER"));
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from inventory_quantity_policy_proposals",
                                            Long.class))
                            .isZero();
                    return null;
                });
    }

    @Test
    void quantityPolicyMovementRollbackDoesNotCreateFalseHistory() {
        var i = create();
        var submitted = submittedPolicy(i);
        var p = policies();
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            service.opening(
                                                    owner,
                                                    i.ingredientId(),
                                                    new Opening(
                                                            UUID.randomUUID(),
                                                            BigDecimal.ONE,
                                                            BigDecimal.ONE));
                                            throw new IllegalStateException("rollback fixture");
                                        }))
                .isInstanceOf(IllegalStateException.class);
        var approved =
                tx.execute(
                        s ->
                                p.approve(
                                        owner,
                                        submitted.proposalId(),
                                        "\"1\"",
                                        "approved",
                                        new QuantityPolicyModels.Approval(
                                                submitted.contentHash(), "No committed history")));
        assertThat(approved.policy().status()).isEqualTo("APPROVED");
    }

    @Test
    void quantityPolicyConcurrentFirstMovementFencesSelfApproval() throws Exception {
        var i = create();
        var submitted = submittedPolicy(i);
        var p = policies();
        var branchB =
                new InventoryIdentity(owner.tenantId(), UUID.randomUUID(), owner.userId(), "OWNER");
        var posted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var posting =
                    pool.submit(
                            () ->
                                    tx.execute(
                                            s -> {
                                                service.opening(
                                                        branchB,
                                                        i.ingredientId(),
                                                        new Opening(
                                                                UUID.randomUUID(),
                                                                BigDecimal.ONE,
                                                                BigDecimal.ONE));
                                                posted.countDown();
                                                try {
                                                    if (!release.await(10, TimeUnit.SECONDS)) {
                                                        throw new IllegalStateException(
                                                                "latch timeout");
                                                    }
                                                } catch (InterruptedException e) {
                                                    Thread.currentThread().interrupt();
                                                    throw new IllegalStateException(e);
                                                }
                                                return null;
                                            }));
            try {
                assertThat(posted.await(10, TimeUnit.SECONDS)).isTrue();
                var approving =
                        pool.submit(
                                () ->
                                        tx.execute(
                                                s ->
                                                        p.approve(
                                                                owner,
                                                                submitted.proposalId(),
                                                                "\"1\"",
                                                                "race",
                                                                new com.bf.inventory.policy
                                                                        .QuantityPolicyModels
                                                                        .Approval(
                                                                        submitted.contentHash(),
                                                                        "Race"))));
                assertThatThrownBy(() -> approving.get(200, TimeUnit.MILLISECONDS))
                        .isInstanceOf(TimeoutException.class);
                release.countDown();
                posting.get(10, TimeUnit.SECONDS);
                assertThatThrownBy(() -> approving.get(10, TimeUnit.SECONDS))
                        .hasCauseInstanceOf(InventoryException.class);
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void quantityPolicyHttpEndpointsPersistRealApprovalWithoutActivatingStock(
            @org.junit.jupiter.api.io.TempDir Path directory) throws Exception {
        var i = create();
        UUID foreign = UUID.randomUUID();
        var recipes = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var recipeId = UUID.randomUUID();
        recipes.createContext("/internal/recipes/production/" + recipeId, exchange -> {
            boolean scoped = foreign.toString().equals(exchange.getRequestHeaders().getFirst("X-Tenant-Id"));
            exchange.sendResponseHeaders(scoped ? 404 : 500, -1);
            exchange.close();
        });
        recipes.start();
        try (var app =
                        new SpringApplicationBuilder(InventoryServiceApplication.class)
                                .run(
                                        "--server.port=0",
                                        "--server.address=127.0.0.1",
                                        "--spring.flyway.enabled=false",
                                        "--spring.datasource.url=" + runtime.getJdbcUrl(),
                                        "--spring.datasource.username=" + role,
                                        "--spring.datasource.password=" + runtime.getPassword(),
                                        "--spring.datasource.hikari.schema=" + schema,
                                        "--inventory.cashflow-secret=qa-transport",
                                        "--services.cashflow.url=http://127.0.0.1:1",
                                        "--services.recipe.url=http://127.0.0.1:" + recipes.getAddress().getPort(),
                                        "--INVENTORY_RECIPE_SECRET=qa-quantity-read",
                                        "--inventory.attachments.directory=" + directory,
                                        "--inventory.internal-secret=qa-quantity-http",
                                        "--inventory.recipe-secret=qa-quantity-read",
                                        "--security.internal.secret-key=qa-quantity-http",
                                        "--ORDER_INVENTORY_SECRET=",
                                        "--inventory.receipt-outbox.scopes=",
                                        "--inventory.stocktake.certification-reference=QA-only-isolated-fixture",
                                        "--inventory.stocktake.inventory-only-scopes="
                                                + owner.tenantId() + "/" + owner.branchId()
                                                + "," + foreign + "/" + owner.branchId());
                var client = HttpClient.newHttpClient()) {
            int port = app.getEnvironment().getProperty("local.server.port", Integer.class);
            String root = "http://127.0.0.1:" + port + "/api/v1/inventory/consumption-policies";
            var json = tools.jackson.databind.json.JsonMapper.builder().findAndAddModules().build();
            Function<String, HttpRequest.Builder> request =
                    url ->
                            HttpRequest.newBuilder(URI.create(url))
                                    .header("X-Internal-Secret", "qa-quantity-http")
                                    .header("X-Tenant-Id", owner.tenantId().toString())
                                    .header("X-Branch-Id", owner.branchId().toString())
                                    .header("X-User-Id", owner.userId().toString())
                                    .header("X-User-Role", "OWNER")
                                    .header("Content-Type", "application/json");
            var created =
                    client.send(
                            request.apply(root)
                                    .header("Idempotency-Key", "http-create")
                                    .POST(
                                            HttpRequest.BodyPublishers.ofString(
                                                    json.writeValueAsString(
                                                            policyInput(
                                                                    i.ingredientId(),
                                                                    "1",
                                                                    "1000",
                                                                    com.bf.inventory.policy
                                                                            .QuantityPolicyModels
                                                                            .UsageRule.DIVISIBLE))))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
            assertThat(created.headers().firstValue("ETag")).contains("\"0\"");
            assertThat(
                            client.send(
                                            HttpRequest.newBuilder(URI.create(root)).GET().build(),
                                            HttpResponse.BodyHandlers.ofString())
                                    .statusCode())
                    .isEqualTo(401);
            assertThat(
                            client.send(
                                            request.apply(root)
                                                    .setHeader(
                                                            "X-Internal-Secret", "wrong-qa-secret")
                                                    .GET()
                                                    .build(),
                                            HttpResponse.BodyHandlers.ofString())
                                    .statusCode())
                    .isEqualTo(401);
            var legacy =
                    client.send(
                            request.apply(
                                            "http://127.0.0.1:"
                                                    + port
                                                    + "/api/v1/ingredients/"
                                                    + i.ingredientId())
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertThat(legacy.statusCode()).as(legacy.body()).isEqualTo(200);
            var view = json.readTree(created.body()).path("data");
            UUID id = UUID.fromString(view.path("proposalId").asText());
            assertThat(
                            client.send(
                                            request.apply(root + "/" + id).GET().build(),
                                            HttpResponse.BodyHandlers.ofString())
                                    .statusCode())
                    .isEqualTo(200);
            var receipt = tx.execute(s -> purchases().create(owner, UUID.randomUUID(),
                    input(i.ingredientId(), "1", "10", "PAID", null)));
            var batch = draft(i, semi());
            String base = "http://127.0.0.1:" + port + "/api/v1/";
            String policy = "inventory/consumption-policies/" + id;
            var foreignSettings = request.apply(base + "inventory/receipt-settings")
                    .setHeader("X-Tenant-Id", foreign.toString()).GET().build();
            var before = client.send(foreignSettings, HttpResponse.BodyHandlers.ofString());
            assertThat(before.statusCode()).isEqualTo(200);
            var update = client.send(request.apply(base + "inventory/receipt-settings")
                    .PUT(HttpRequest.BodyPublishers.ofString("{\"warningPercent\":12,\"approvalPercent\":45}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertThat(update.statusCode()).as("settings change").isEqualTo(200);
            var after = client.send(foreignSettings, HttpResponse.BodyHandlers.ofString());
            assertThat(json.readTree(after.body()).path("data")).isEqualTo(json.readTree(before.body()).path("data"));
            assertThat(json.readTree(update.body()).path("data")).isNotEqualTo(json.readTree(after.body()).path("data"));
            var supplier = client.send(request.apply(base + "suppliers")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"QA Supplier\"}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(supplier.statusCode()).as("supplier create").isIn(200, 201);
            var supplierId = UUID.fromString(json.readTree(supplier.body()).at("/data/supplierId").asText());
            byte[] image = Base64.getDecoder().decode(
                    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aF1sAAAAASUVORK5CYII=");
            var uploaded = client.send(request.apply(base + "inventory/attachments")
                    .setHeader("Content-Type", "multipart/form-data; boundary=us19")
                    .POST(HttpRequest.BodyPublishers.ofByteArrays(List.of(
                            ("--us19\r\nContent-Disposition: form-data; name=\"file\"; filename=\"qa.png\"\r\n"
                                    + "Content-Type: image/png\r\n\r\n").getBytes(UTF_8),
                            image, "\r\n--us19--\r\n".getBytes(UTF_8)))).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(uploaded.statusCode()).as("file upload").isEqualTo(200);
            var file = UUID.fromString(json.readTree(uploaded.body()).at("/data/attachmentId").asText());
            assertThat(directory.resolve(owner.tenantId().toString()).resolve(file + ".bin")).hasBinaryContent(image);
            String fileUrl = base + "inventory/attachments/" + file;
            var download = client.send(request.apply(fileUrl).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertThat(download.statusCode()).isEqualTo(200);
            assertThat(download.body()).isEqualTo(image);
            var opening = client.send(request.apply(base + "ingredients/" + i.ingredientId() + "/opening-stock")
                    .setHeader("X-Tenant-Id", foreign.toString())
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of(
                            "confirmKey", UUID.randomUUID(), "quantity", 1, "unitCost", 10)))).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(opening.statusCode()).isIn(403, 404);
            var blockedSubmit = client.send(request.apply(root + "/" + id + "/submissions")
                    .setHeader("X-Tenant-Id", foreign.toString())
                    .header("If-Match", "\"0\"")
                    .header("Idempotency-Key", "http-submit")
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(blockedSubmit.statusCode()).isIn(403, 404);
            var submitted =
                    client.send(
                            request.apply(root + "/" + id + "/submissions")
                                    .header("If-Match", "\"0\"")
                                    .header("Idempotency-Key", "http-submit")
                                    .POST(HttpRequest.BodyPublishers.noBody())
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(200);
            var approval =
                    new QuantityPolicyModels.Approval(
                            view.path("contentHash").asText(), "Real persisted QA approval");
            var blockedApproval = client.send(request.apply(root + "/" + id + "/approvals")
                    .setHeader("X-Tenant-Id", foreign.toString())
                    .header("If-Match", "\"1\"")
                    .header("Idempotency-Key", "http-approve")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(approval))).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(blockedApproval.statusCode()).isIn(403, 404);
            var approved =
                    client.send(
                            request.apply(root + "/" + id + "/approvals")
                                    .header("If-Match", "\"1\"")
                                    .header("Idempotency-Key", "http-approve")
                                    .POST(
                                            HttpRequest.BodyPublishers.ofString(
                                                    json.writeValueAsString(approval)))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertThat(approved.statusCode()).as(approved.body()).isEqualTo(200);
            assertThat(json.readTree(approved.body()).at("/data/status").asText())
                    .isEqualTo("APPROVED");
            assertThat(json.readTree(approved.body()).at("/data/approvedBy").asText())
                    .isEqualTo(owner.userId().toString());
            tx.execute(
                    s -> {
                        new InventoryRepository(jdbc).scope(owner);
                        assertThat(
                                        jdbc.queryForObject(
                                                "select count(*) from stock_movements where tenant_id=?",
                                                Long.class,
                                                owner.tenantId()))
                                .isZero();
                        return null;
                    });
            var raw = create();
            var output = semi();
            opening(raw);
            var document = post(draft(raw, output), productionInput(raw, "1000", Instant.now().minusSeconds(7200), 60, "0"));
            var lot = tx.execute(s -> production().lots(owner, output.ingredientId())).getFirst();
            var purchase = confirm(purchases(), tx.execute(s -> purchases().create(owner, UUID.randomUUID(),
                    input(raw.ingredientId(), "1", "10", "PAID", null))), false);
            var outbox = new ReceiptOutbox(new InventoryRepository(jdbc));
            var event = tx.execute(s -> outbox.events(owner, "PENDING")).stream()
                    .filter(e -> e.receiptId().equals(purchase.receiptId())).findFirst().orElseThrow().eventId();
            for (String route : List.of("stock-receipts/outbox/dispatch", "inventory/production-costs/reconcile")) {
                var result = client.send(request.apply(base + route).setHeader("X-Tenant-Id", foreign.toString())
                        .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
                assertThat(result.statusCode()).as(route).isEqualTo(200);
                assertThat(json.readTree(result.body()).path("data").asInt(-1)).as(route).isZero();
            }
            for (String route : List.of("inventory/production-deficits", "stock-receipts/drawers", "inventory/owner-activity")) {
                var result = client.send(request.apply(base + route).setHeader("X-Tenant-Id", foreign.toString())
                        .GET().build(), HttpResponse.BodyHandlers.ofString());
                assertThat(result.statusCode()).as(route).isEqualTo(200);
                var rows = json.readTree(result.body()).path("data");
                if (rows.isObject()) {
                    rows = rows.path("entries");
                }
                assertThat(rows.isArray() && rows.isEmpty()).as(route).isTrue();
            }
            for (var tenant : List.of(owner.tenantId(), foreign)) {
                var export = client.send(request.apply(base + "stock-balances/export")
                        .setHeader("X-Tenant-Id", tenant.toString()).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
                assertThat(export.statusCode()).isEqualTo(200);
                boolean found = false;
                try (var zip = new ZipInputStream(new ByteArrayInputStream(export.body()))) {
                    while (zip.getNextEntry() != null) {
                        found |= new String(zip.readAllBytes(), UTF_8).contains(i.ingredientCode());
                    }
                }
                assertThat(found).isEqualTo(tenant.equals(owner.tenantId()));
            }
            var stock = stocktake();
            for (String path : List.of(
                    "ingredients/" + i.ingredientId(),
                    "stock-balances/" + i.ingredientId(),
                    "stock-receipts/" + receipt.receiptId(),
                    "stock-receipts/" + receipt.receiptId() + "/quote",
                    "inventory/processing-documents/" + document.documentId(),
                    "inventory/production-lots?ingredientId=" + output.ingredientId(),
                    "inventory/production-batches/" + batch.batchId(),
                    "inventory/stocktakes/" + stock.stocktakeId(),
                    policy)) {
                var allowed = client.send(request.apply(base + path).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertThat(allowed.statusCode()).as("owner %s", path).isEqualTo(200);
                var denied = client.send(request.apply(base + path)
                        .setHeader("X-Tenant-Id", foreign.toString()).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertThat(denied.statusCode()).as("foreign %s", path).isIn(403, 404);
                assertThat(denied.body()).doesNotContain(owner.tenantId().toString(), owner.userId().toString());
            }
            String stockPath = "inventory/stocktakes/" + stock.stocktakeId();
            String receiptPath = "stock-receipts/" + receipt.receiptId();
            String ingredientPath = "ingredients/" + i.ingredientId();
            var review = StocktakeModels.ReviewInput.defaults();
            record Attempt(String method, String path, Object input) {}

            var attempts = new ArrayList<Attempt>();
            attempts.add(new Attempt("POST", "inventory/production-batches",
                    new ProductionModels.DraftInput(UUID.randomUUID(), recipeId, BigDecimal.ONE)));
            attempts.add(new Attempt("POST", "stock-receipts/outbox/" + event + "/replay", null));
            attempts.add(new Attempt("POST", "inventory/production-deficits/reconcile?ingredientId=" + output.ingredientId(), null));
            attempts.add(new Attempt("POST", "inventory/production-lots/" + lot.lotId() + "/waste",
                    new ProductionModels.Waste(UUID.randomUUID(), new BigDecimal("1000"), "EXPIRED")));
            for (String command : List.of("cancel", "reject", "recount", "submit")) {
                attempts.add(new Attempt("POST", stockPath + "/" + command, new StocktakeModels.Action("QA")));
            }
            attempts.add(new Attempt("GET", stockPath + "/review", null));
            attempts.add(new Attempt("POST", stockPath + "/review", review));
            attempts.add(new Attempt("POST", stockPath + "/approve", new StocktakeModels.Approve("QA", "QA", review)));
            attempts.add(new Attempt("PUT", stockPath + "/details/" + stock.details().getFirst().detailId(),
                    new StocktakeModels.Count(List.of(), StocktakeModels.Reason.COUNT_ERROR)));
            attempts.add(new Attempt("PUT", receiptPath, input(i.ingredientId(), "1", "10", "PAID", null)));
            attempts.add(new Attempt("POST", receiptPath + "/copy", null));
            attempts.add(new Attempt("POST", receiptPath + "/confirm", new PurchaseModels.Confirm(UUID.randomUUID(), true, null)));
            attempts.add(new Attempt("PATCH", ingredientPath, Map.of("isActive", false)));
            attempts.add(new Attempt("PUT", ingredientPath + "/barcode", Map.of("barcode", "1234567890128")));
            attempts.add(new Attempt("DELETE", "inventory/production-batches/" + batch.batchId(), null));
            for (String path : List.of("stock-movements", "stock-movements/export")) {
                attempts.add(new Attempt("GET", path + "?ingredientId=" + i.ingredientId(), null));
            }
            attempts.add(new Attempt("GET", "inventory/attachments/" + file, null));
            attempts.add(new Attempt("GET", "suppliers/" + supplierId + "/debt", null));
            var adjustment = Map.of("replacementReceiptId", UUID.randomUUID(), "reason", "QA");
            attempts.add(new Attempt("POST", receiptPath + "/adjustment-quote", adjustment));
            attempts.add(new Attempt("POST", receiptPath + "/adjust", Map.of("replacementReceiptId",
                    adjustment.get("replacementReceiptId"), "reason", "QA", "confirmKey", UUID.randomUUID(),
                    "approvalId", UUID.randomUUID(), "acknowledgeWarnings", true)));
            attempts.add(new Attempt("POST", "stock-receipts", input(i.ingredientId(), "1", "10", "PAID", null)));
            String production = "inventory/production-batches/" + batch.batchId();
            attempts.add(new Attempt("POST", production + "/confirm", productionInput(i, "1000", Instant.now(), 60, "0")));
            attempts.add(new Attempt("POST", production + "/reverse", new ProductionModels.Reversal(UUID.randomUUID(), "QA")));
            attempts.add(new Attempt("POST", "inventory/consumption-policies",
                    policyInput(i.ingredientId(), "1", "1000", QuantityPolicyModels.UsageRule.DIVISIBLE)));
            var errors = new ArrayList<String>();
            for (var attempt : attempts) {
                var payload = attempt.input() == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(attempt.input()));
                var denied = client.send(request.apply(base + attempt.path())
                        .setHeader("X-Tenant-Id", foreign.toString())
                        .header("If-Match", "\"0\"")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .method(attempt.method(), payload).build(), HttpResponse.BodyHandlers.ofString());
                if (denied.statusCode() != 403 && denied.statusCode() != 404) {
                    errors.add(attempt.method() + " " + attempt.path() + " " + denied.statusCode());
                }
            }
            for (String path : List.of("ingredients", "stock-balances", "stock-receipts", "inventory/stocktakes",
                    "stock-receipts/outbox?status=PENDING", "suppliers", "ingredients/lookup?q=" + i.ingredientCode())) {
                var visible = client.send(request.apply(base + path).GET().build(), HttpResponse.BodyHandlers.ofString());
                var hidden = client.send(request.apply(base + path).setHeader("X-Tenant-Id", foreign.toString())
                        .GET().build(), HttpResponse.BodyHandlers.ofString());
                var key = switch (path) {
                    case "stock-receipts/outbox?status=PENDING" -> event;
                    case "suppliers" -> supplierId;
                    case "stock-receipts" -> receipt.receiptId();
                    case "inventory/stocktakes" -> stock.stocktakeId();
                    default -> i.ingredientId();
                };
                assertThat(visible.statusCode()).as(path).isEqualTo(200);
                assertThat(visible.body()).as(path).contains(key.toString());
                assertThat(hidden.statusCode()).as(path).isEqualTo(200);
                assertThat(hidden.body()).as(path).doesNotContain(key.toString(), owner.tenantId().toString());
            }
            var sameCode = new CreateIngredient(i.ingredientCode(), "Foreign tea", "g", null, null,
                    BigDecimal.ZERO, List.of(new Unit("kg", new BigDecimal("1000"))), false);
            var otherIngredient = client.send(request.apply(base + "ingredients")
                    .setHeader("X-Tenant-Id", foreign.toString())
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(sameCode))).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(otherIngredient.statusCode()).as("foreign create").isEqualTo(201);
            var foreignId = json.readTree(otherIngredient.body()).at("/data/ingredientId").asText();
            assertThat(foreignId).isNotBlank().isNotEqualTo(i.ingredientId().toString());
            var snapshot = client.send(request.apply(base + "inventory/stocktakes")
                    .setHeader("X-Tenant-Id", foreign.toString()).header("Idempotency-Key", UUID.randomUUID().toString())
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(
                            new StocktakeModels.Create(StocktakeModels.Scope.ALL, null)))).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(snapshot.statusCode()).as("foreign count").isEqualTo(201);
            assertThat(snapshot.body()).contains(foreignId).doesNotContain(i.ingredientId().toString(), stock.stocktakeId().toString());
            assertThat(errors).isEmpty();
        } finally {
            recipes.stop(0);
        }

    }

    @Test
    void quantityPolicyConcurrentApprovalsCommitOneImmutableDefinition() throws Exception {
        var i = create();
        var submitted = submittedPolicy(i);
        var p = policies();
        var other =
                new InventoryIdentity(
                        owner.tenantId(), owner.branchId(), UUID.randomUUID(), "OWNER");
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var tasks =
                    List.<Callable<Boolean>>of(
                            () -> {
                                start.await();
                                try {
                                    tx.execute(
                                            s ->
                                                    p.approve(
                                                            owner,
                                                            submitted.proposalId(),
                                                            "\"1\"",
                                                            "race-A",
                                                            new com.bf.inventory.policy
                                                                    .QuantityPolicyModels.Approval(
                                                                    submitted.contentHash(), "A")));
                                    return true;
                                } catch (InventoryException e) {
                                    assertThat(e.status()).isEqualTo(412);
                                    return false;
                                }
                            },
                            () -> {
                                start.await();
                                try {
                                    tx.execute(
                                            s ->
                                                    p.approve(
                                                            other,
                                                            submitted.proposalId(),
                                                            "\"1\"",
                                                            "race-B",
                                                            new com.bf.inventory.policy
                                                                    .QuantityPolicyModels.Approval(
                                                                    submitted.contentHash(), "B")));
                                    return true;
                                } catch (InventoryException e) {
                                    assertThat(e.status()).isEqualTo(412);
                                    return false;
                                }
                            });
            var a = pool.submit(tasks.get(0));
            var b = pool.submit(tasks.get(1));
            start.countDown();
            assertThat(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from inventory_quantity_policy_definitions where ingredient_id=?",
                                            Long.class,
                                            i.ingredientId()))
                            .isEqualTo(1);
                    return null;
                });
    }

    @Test
    void outboxQuarantineReplayKeepsIdentityAndRecordsAudit() {
        var i = create();
        var p = purchases();
        var done =
                confirm(
                        p,
                        tx.execute(
                                s ->
                                        p.create(
                                                owner,
                                                UUID.randomUUID(),
                                                input(i.ingredientId(), "1", "1", "PAID", null))),
                        false);
        var outbox = new ReceiptOutbox(new InventoryRepository(jdbc));
        var pending = tx.execute(s -> outbox.events(owner, "PENDING"));
        UUID event =
                pending.stream()
                        .filter(e -> e.receiptId().equals(done.receiptId()))
                        .findFirst()
                        .orElseThrow()
                        .eventId();
        for (int n = 0; n < 8; n++) {
            tx.execute(
                    s -> {
                        outbox.result(owner, event, false);
                        return null;
                    });
        }
        assertThat(
                        tx.execute(s -> outbox.events(owner, "DEAD")).stream()
                                .anyMatch(e -> e.eventId().equals(event)))
                .isTrue();
        tx.execute(
                s -> {
                    outbox.replay(owner, event);
                    return null;
                });
        assertThat(
                        tx.execute(s -> outbox.events(owner, "PENDING")).stream()
                                .anyMatch(e -> e.eventId().equals(event) && e.attempts() == 0))
                .isTrue();
        tx.execute(
                s -> {
                    new InventoryRepository(jdbc).scope(owner);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select count(*) from inventory_outbox_audit where event_id=?",
                                            Long.class,
                                            event))
                            .isEqualTo(9);
                    return null;
                });
    }

    @Test
    void supplierPaymentsSerializeAndReplayWithinBranch() {
        var i = create();
        var p = purchases();
        var supplier = tx.execute(s -> p.supplier(
                owner, new PurchaseModels.SupplierInput("Debt test", null, null))).supplierId();
        confirm(p, tx.execute(s -> p.create(owner, UUID.randomUUID(),
                input(i.ingredientId(), "10", "10", "DEBT", supplier))), false);
        var staff = new InventoryIdentity(owner.tenantId(), owner.branchId(), UUID.randomUUID(), "STOREKEEPER");
        var first = new PurchaseService.Settlement(UUID.randomUUID(), BigDecimal.valueOf(60), "BANK", null);
        var payment = tx.execute(s -> p.settle(staff, supplier, first));
        assertThat(tx.execute(s -> p.settle(staff, supplier, first)).paymentId()).isEqualTo(payment.paymentId());
        assertThat(tx.execute(s -> p.debt(owner, supplier)).payableBalance()).isEqualByComparingTo("40");
        for (var bad : List.of(
                new PurchaseService.Settlement(first.requestId(), BigDecimal.ONE, "BANK", null),
                new PurchaseService.Settlement(UUID.randomUUID(), BigDecimal.valueOf(41), "BANK", null),
                new PurchaseService.Settlement(UUID.randomUUID(), BigDecimal.ONE, "CASH", UUID.randomUUID()))) {
            assertThatThrownBy(() -> tx.execute(s -> p.settle(staff, supplier, bad)))
                    .isInstanceOf(InventoryException.class);
        }
        var manager = new InventoryIdentity(owner.tenantId(), owner.branchId(), owner.userId(), "MANAGER");
        var other = new InventoryIdentity(owner.tenantId(), UUID.randomUUID(), owner.userId(), "OWNER");
        for (var denied : List.of(manager, other)) {
            assertThatThrownBy(() -> tx.execute(s -> p.settle(denied, supplier, first)))
                    .isInstanceOf(InventoryException.class);
        }
        tx.execute(s -> p.settle(owner, supplier,
                new PurchaseService.Settlement(UUID.randomUUID(), BigDecimal.valueOf(40), "CASH", null)));
        assertThat(tx.execute(s -> p.debt(owner, supplier)).payableBalance()).isZero();
        assertThat(tx.execute(s -> p.payments(owner, supplier)).size()).isEqualTo(2);
        var queue = new ReceiptOutbox(new InventoryRepository(jdbc));
        var events = tx.execute(s -> queue.pending(owner));
        assertThat(events).hasSize(2).extracting("receiptId").contains(payment.paymentId());
        assertThat(tx.execute(s -> queue.pending(owner, payment.paymentId())).size()).isOne();
        tx.executeWithoutResult(s -> queue.result(owner, payment.paymentId().equals(events.getFirst().receiptId())
                ? events.getFirst().eventId() : events.getLast().eventId(), true));
        assertThat(tx.execute(s -> p.settle(staff, supplier, first)).status()).isEqualTo("DELIVERED");
    }
}
