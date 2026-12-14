package com.bf.inventory.service;

import static com.bf.inventory.service.InventoryPostgresTest.adminJdbc;
import static com.bf.inventory.service.InventoryPostgresTest.jdbc;
import static com.bf.inventory.service.InventoryPostgresTest.schema;
import static com.bf.inventory.service.InventoryPostgresTest.tx;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.stocktake.StocktakeModels;
import com.bf.inventory.stocktake.StocktakeService;
import com.bf.inventory.audit.InventoryActivity;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.security.InventoryIdentity;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;
import java.util.UUID;

@EnabledIfEnvironmentVariable(
        named = "INVENTORY_TEST_JDBC_URL",
        matches = ".*[/]inventory_us40_test([?].*)?")
class InventoryActivityPostgresTest {
    private final InventoryPostgresTest fixture = new InventoryPostgresTest();
    private final InventoryIdentity owner = fixture.owner;

    @BeforeAll
    static void start() {
        InventoryPostgresTest.start();
    }

    @AfterAll
    static void stop() {
        InventoryPostgresTest.stop();
    }

    @Test
    void balanceHistoryUsesCommittedQuantitiesAndActor() {
        var history = new InventoryActivity(new InventoryRepository(jdbc));
        var raw = fixture.create();
        fixture.opening(raw);
        var counted = fixture.count(fixture.stocktake(), raw.ingredientId(), "995");
        var submitted = fixture.submit(counted);
        var quote = fixture.review(submitted);
        var input = new StocktakeModels.Approve(quote.fingerprint(), "Reviewed",
                StocktakeModels.ReviewInput.defaults());
        tx.execute(s -> fixture.stocktakes().approve(owner, submitted.stocktakeId(),
                StocktakeService.etag(submitted), UUID.randomUUID(), input));
        var kind = InventoryActivity.ActivityKind.STOCKTAKE_ADJUST;
        var page = tx.execute(s -> history.list(owner, owner.userId(), kind, null, null, 0));
        assertThat(page.entries()).hasSize(1);
        var event = page.entries().getFirst();
        assertThat(event.resourceId()).isEqualTo(raw.ingredientId());
        assertThat(event.beforeValue()).isEqualTo("1000.000");
        assertThat(event.afterValue()).isEqualTo("995.000");
        var excluded = tx.execute(s -> history.list(owner, UUID.randomUUID(), kind, null, null, 0));
        assertThat(excluded.entries()).isEmpty();
    }

    @Test
    void ownerHistoryRetainsOnlyScopedSafeActivity() {
        var history = new InventoryActivity(new InventoryRepository(jdbc));
        var raw = fixture.create();
        var first = fixture.count(fixture.stocktake(), raw.ingredientId(), "3");
        fixture.count(first, raw.ingredientId(), "5");
        var rows =
                tx.execute(
                        s ->
                                history.list(
                                        owner,
                                        owner.userId(),
                                        InventoryActivity.ActivityKind.COUNT,
                                        null,
                                        null,
                                        0));
        assertThat(rows.entries()).hasSize(2);
        assertThat(rows.entries().getFirst().beforeValue()).isEqualTo("3.000");
        assertThat(rows.entries().getFirst().afterValue()).isEqualTo("5.000");
        assertThat(rows.toString()).doesNotContain("physical-count-reviewed", "shelf");
        var manager =
                new InventoryIdentity(
                        owner.tenantId(), owner.branchId(), owner.userId(), "MANAGER");
        assertThatThrownBy(() -> tx.execute(s -> history.list(manager, null, null, null, null, 0)))
                .isInstanceOf(InventoryException.class);
        for (var foreign :
                List.of(
                        new InventoryIdentity(
                                owner.tenantId(), UUID.randomUUID(), owner.userId(), "OWNER"),
                        new InventoryIdentity(
                                UUID.randomUUID(), owner.branchId(), owner.userId(), "OWNER"))) {
            var hidden = tx.execute(s -> history.list(foreign, null, null, null, null, 0));
            assertThat(hidden.entries()).isEmpty();
        }
        adminJdbc.update(
                "insert into "
                        + schema
                        + ".inventory_stocktake_audit(audit_id,tenant_id,branch_id,stocktake_id,round_id,"
                        + "action,actor_id,payload,created_at)"
                        + " values (?,?,?,?,?,'SUBMIT',?,'{}',now()-interval '13 months')",
                UUID.randomUUID(),
                owner.tenantId(),
                owner.branchId(),
                first.stocktakeId(),
                first.roundId(),
                owner.userId());
        var expired =
                tx.execute(
                        s ->
                                history.list(
                                        owner,
                                        null,
                                        InventoryActivity.ActivityKind.SUBMIT,
                                        null,
                                        null,
                                        0));
        assertThat(expired.entries()).isEmpty();
        assertThatThrownBy(
                        () ->
                                adminJdbc.update(
                                        "update "
                                                + schema
                                                + ".inventory_stocktake_audit set action='REJECT'"
                                                + " where tenant_id=?",
                                        owner.tenantId()))
                .isInstanceOf(RuntimeException.class);
    }
}
