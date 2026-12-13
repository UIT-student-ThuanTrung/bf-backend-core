package com.bf.inventory.service;

import static com.bf.inventory.service.InventoryPostgresTest.jdbc;
import static com.bf.inventory.service.InventoryPostgresTest.tx;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.inventory.api.PurchaseModels.Confirm;
import com.bf.inventory.api.PurchaseModels.Phase;
import com.bf.inventory.api.PurchaseModels.Transition;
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
class ReceiptDrawerPostgresTest {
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

    private void drawer(PurchaseService p, UUID shift, Phase phase) {
        tx.executeWithoutResult(
                s ->
                        p.changeDrawer(
                                new Transition(
                                        owner.tenantId(), owner.branchId(), shift, "A", phase)));
    }

    @Test
    void drawerSelectionAndRetryRemainBoundAfterClose() {
        var ingredient = fixture.create();
        var p = fixture.purchases();
        var shift = UUID.randomUUID();
        var draft =
                tx.execute(
                        s ->
                                p.create(
                                        owner,
                                        UUID.randomUUID(),
                                        fixture.input(
                                                ingredient.ingredientId(),
                                                "1",
                                                "100",
                                                "PAID",
                                                null)));
        var quote = tx.execute(s -> p.quote(owner, draft.receiptId()));
        var cmd = new Confirm(UUID.randomUUID(), true, null, shift);
        drawer(p, shift, Phase.PREPARING);
        assertThatThrownBy(() -> fixture.confirm(p, draft, false)).hasMessageContaining("drawer");
        drawer(p, shift, Phase.OPEN);
        assertThatThrownBy(() -> fixture.confirm(p, draft, false)).hasMessageContaining("drawer");
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                p.confirm(
                                                        owner,
                                                        draft.receiptId(),
                                                        PurchaseService.etag(draft),
                                                        new Confirm(
                                                                cmd.confirmKey(),
                                                                true,
                                                                null,
                                                                UUID.randomUUID()),
                                                        quote.fingerprint(),
                                                        false)))
                .hasMessageContaining("drawer");
        var result =
                tx.execute(
                        s ->
                                p.confirm(
                                        owner,
                                        draft.receiptId(),
                                        PurchaseService.etag(draft),
                                        cmd,
                                        quote.fingerprint(),
                                        false));
        assertThat(result.status()).isEqualTo("CONFIRMED");
        var outbox = new ReceiptOutbox(new InventoryRepository(jdbc));
        var event = tx.execute(s -> outbox.pending(owner)).getFirst();
        assertThat(event.shiftId()).isEqualTo(shift);
        assertThat(event.schemaVersion()).isEqualTo(2);
        assertThatThrownBy(() -> drawer(p, shift, Phase.FROZEN))
                .hasMessageContaining("Outstanding");
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s -> {
                                            new InventoryRepository(jdbc).scope(owner);
                                            return jdbc.update(
                                                    "UPDATE inventory_receipt_outbox SET"
                                                        + " shift_id=NULL WHERE event_id=?",
                                                    event.eventId());
                                        }))
                .hasMessageContaining("immutable");
        tx.executeWithoutResult(s -> outbox.result(owner, event.eventId(), true));
        drawer(p, shift, Phase.FROZEN);
        drawer(p, shift, Phase.LOCKED);
        assertThat(
                        tx.execute(
                                        s ->
                                                p.confirm(
                                                        owner,
                                                        draft.receiptId(),
                                                        PurchaseService.etag(draft),
                                                        cmd,
                                                        null,
                                                        false))
                                .receiptId())
                .isEqualTo(draft.receiptId());
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        s ->
                                                p.confirm(
                                                        owner,
                                                        draft.receiptId(),
                                                        PurchaseService.etag(draft),
                                                        new Confirm(cmd.confirmKey(), true, null),
                                                        null,
                                                        false)))
                .hasMessageContaining("differs");
    }

    @Test
    void drawerIsolationAndMonotonicTransition() {
        var p = fixture.purchases();
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        for (var id : List.of(first, second)) {
            drawer(p, id, Phase.PREPARING);
            drawer(p, id, Phase.OPEN);
            drawer(p, id, Phase.OPEN);
        }
        var visible = tx.execute(s -> p.drawers(owner));
        assertThat(visible).hasSize(2);
        for (var other :
                List.of(
                        new InventoryIdentity(
                                owner.tenantId(), UUID.randomUUID(), owner.userId(), "OWNER"),
                        new InventoryIdentity(
                                UUID.randomUUID(), owner.branchId(), owner.userId(), "OWNER"))) {
            var foreign = tx.execute(s -> p.drawers(other));
            assertThat(foreign).isEmpty();
        }
        drawer(p, first, Phase.FROZEN);
        assertThatThrownBy(() -> drawer(p, first, Phase.OPEN)).hasMessageContaining("Stale");
        assertThat(tx.execute(s -> p.drawers(owner)).getFirst().shiftId()).isEqualTo(second);
    }

    @Test
    void unallocatedCashOutboxBlocksDrawerAdmissionUntilDelivery() {
        var ingredient = fixture.create();
        var p = fixture.purchases();
        var shift = UUID.randomUUID();
        fixture.confirm(
                p,
                tx.execute(
                        s ->
                                p.create(
                                        owner,
                                        UUID.randomUUID(),
                                        fixture.input(
                                                ingredient.ingredientId(),
                                                "1",
                                                "10",
                                                "PAID",
                                                null))),
                false);
        var outbox = new ReceiptOutbox(new InventoryRepository(jdbc));
        var event = tx.execute(s -> outbox.pending(owner)).getFirst();
        assertThat(event.shiftId()).isNull();
        assertThat(event.schemaVersion()).isEqualTo(1);
        assertThatThrownBy(() -> drawer(p, shift, Phase.PREPARING))
                .hasMessageContaining("Outstanding");
        tx.executeWithoutResult(s -> outbox.result(owner, event.eventId(), true));
        drawer(p, shift, Phase.PREPARING);
        drawer(p, shift, Phase.OPEN);
    }
}
