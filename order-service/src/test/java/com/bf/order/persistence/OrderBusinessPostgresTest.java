package com.bf.order.persistence;

import java.time.temporal.ChronoUnit;
import com.bf.order.service.TableReservations;
import java.util.concurrent.CyclicBarrier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bf.order.OrderServiceApplication;
import com.bf.order.api.OrderApi.CancelItemInput;
import com.bf.order.api.OrderApi.Create;
import com.bf.order.api.OrderApi.ItemInput;
import com.bf.order.api.OrderApi.MergeOrderInput;
import com.bf.order.api.OrderApi.PaymentInput;
import com.bf.order.api.OrderApi.Result;
import com.bf.order.api.OrderApi.Send;
import com.bf.order.api.OrderApi.SplitOrderInput;
import com.bf.order.context.OrderJobExecutor;
import com.bf.order.domain.SentItemChange;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.EqualBills;
import com.bf.order.domain.OrderLookup;
import com.bf.order.domain.Order;
import com.bf.order.domain.SentItemChange.Reason;
import com.bf.order.domain.OrderFailure;
import com.bf.order.domain.RecipeReferenceSet;
import com.bf.order.domain.TakeawayPolicy;
import com.bf.order.domain.VatCalculator;
import com.bf.order.integration.OrderDependencies;
import com.bf.order.security.OrderScope;
import com.bf.order.service.OrderContactAuthorities;
import com.bf.order.service.OrderContactService;
import com.bf.order.service.OrderContactWindow;
import com.bf.order.service.OrderOutbox;
import com.bf.order.service.CancellationReport;
import com.bf.order.service.OrderActivity;
import com.bf.order.service.OrderService;
import com.bf.order.service.VietQrPaymentService;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.LocalDate;
import java.time.ZoneId;
import com.bf.order.service.SalesReport;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Production migration + full HTTP/security chain, using owner test doubles only (not owner E2E).
 */
@Tag("order-postgres")
class OrderBusinessPostgresTest {
    private static void assertScopedReport(String path, OrderScope owner) throws Exception {
        var other = new OrderScope(UUID.randomUUID(), branch, actor, owner.role());
        for (var identity : List.of(owner, other)) {
            var response = orderHttp(path, 0, "report", null, identity, "GET");
            assertThat(response.statusCode()).as(path).isEqualTo(200);
            var entries = json.readTree(response.body()).at("/data/entries");
            assertThat(entries.isArray()).isTrue();
            assertThat(entries.isEmpty()).isEqualTo(identity.equals(other));
        }
    }

    @Test
    void lookupIsBranchScopedAndRejectsStaffAndInvalidFilters() {
        var order = create(UUID.randomUUID()).order();
        var owner = role(OrderScope.Role.OWNER);
        var prefix = order.orderId().toString().substring(0, 8);
        assertThat(as(owner, () -> service.lookup(false, prefix, 0))).singleElement()
                .satisfies(row -> assertThat(row.orderId()).isEqualTo(order.orderId()));
        assertThat(as(owner, () -> service.lookup(true, "", 0))).isEmpty();
        assertThat(as(role(OrderScope.Role.MANAGER), () -> service.lookup(false, prefix, 1))).isEmpty();
        var other = new OrderScope(tenant, UUID.randomUUID(), actor, owner.role());
        var filter = new OrderLookup.Filters(null, null, Order.Status.DRAFT, Order.Type.DINE_IN,
                order.tableId(), actor, null, null);
        assertThat(as(owner, () -> service.lookup(false, prefix, 0, filter))).singleElement().satisfies(row -> {
            assertThat(row.createdBy()).isEqualTo(actor);
            assertThat(row.tableId()).isEqualTo(order.tableId());
            assertThat(row.itemTotal()).isZero();
            assertThat(row.refunds()).isEmpty();
        });
        assertThat(as(other, () -> service.lookup(false, prefix, 0, filter))).isEmpty();
        var paid = new OrderLookup.Filters(null, null, null, null, null, null, actor, "CASH");
        assertThat(as(owner, () -> service.lookup(false, prefix, 0, paid))).isEmpty();
        assertThatThrownBy(() -> as(role(OrderScope.Role.MANAGER), () -> service.lookup(false, prefix, 0, filter)))
                .isInstanceOf(OrderFailure.class);
        assertThat(as(other, () -> service.lookup(false, prefix, 0))).isEmpty();
        assertThatThrownBy(() -> as(scope, () -> service.lookup(false, "", 0))).isInstanceOf(OrderFailure.class);
        assertThatThrownBy(() -> as(owner, () -> service.lookup(false, "%", 0))).isInstanceOf(OrderFailure.class);
        assertThatThrownBy(() -> as(owner, () -> service.lookup(false, "", -1))).isInstanceOf(OrderFailure.class);
    }

    @Test
    void cancellationReportReadsCommittedScopeAndHidesLegacyReasons() throws Exception {
        var report = new CancellationReport(transactions);
        var owner = role(OrderScope.Role.OWNER);
        for (String code : List.of("INPUT_ERROR", "legacy free text")) {
            var sent = send(add(create(UUID.randomUUID()))).order();
            var line = sent.items().getFirst().orderItemId();
            var key = UUID.randomUUID().toString();
            var input = new CancelItemInput(code);
            as(scope, () -> service.cancelItem(sent.orderId(), line, sent.version(), key, input));
            as(scope, () -> service.cancelItem(sent.orderId(), line, sent.version(), key, input));
        }
        var page = as(owner, () -> report.list(actor, null, null, null, 0));
        assertThat(page.entries()).hasSize(2);
        assertThat(page.entries()).extracting(CancellationReport.CancelledLine::reason)
                .containsExactlyInAnyOrder(Reason.INPUT_ERROR, null);
        assertThat(page.toString()).doesNotContain("legacy free text");
        var immutable = page.entries().stream().filter(row -> row.reason() == Reason.INPUT_ERROR)
                .findFirst().orElseThrow();
        String outbox = schema + ".order_outbox";
        assertThatThrownBy(() -> root.update("UPDATE " + outbox
                + " SET payload = jsonb_set(payload, '{reason}', to_jsonb('OTHER'::text)) WHERE event_id=?",
                immutable.eventId())).hasMessageContaining("Order cancellation history is immutable");
        assertThatThrownBy(() -> root.update("UPDATE " + outbox + " SET actor_id=? WHERE event_id=?",
                UUID.randomUUID(), immutable.eventId())).hasMessageContaining("Order cancellation history is immutable");
        assertThatThrownBy(() -> root.update("DELETE FROM " + outbox + " WHERE event_id=?",
                immutable.eventId())).hasMessageContaining("Order cancellation history is immutable");
        assertThat(root.update("UPDATE " + outbox + " SET acknowledged_at=now(), attempts=attempts+1"
                + " WHERE event_id=?", immutable.eventId())).isEqualTo(1);
        var acknowledged = as(owner, () -> report.list(actor, Reason.INPUT_ERROR, null, null, 0))
                .entries().getFirst();
        assertThat(acknowledged.kitchenAcknowledged()).isTrue();
        assertThat(acknowledged.actorId()).isEqualTo(actor);
        assertThat(as(owner, () -> report.list(actor, Reason.INPUT_ERROR, null, null, 0)).entries()).hasSize(1);
        assertThat(as(owner, () -> report.list(UUID.randomUUID(), null, null, null, 0)).entries()).isEmpty();
        assertThat(as(owner, () -> report.list(null, null, null, Instant.EPOCH, 0)).entries()).isEmpty();
        assertThatThrownBy(() -> as(scope, () -> report.list(null, null, null, null, 0))).hasMessage("OWNER_REQUIRED");
        assertScopedReport("cancellations", owner);
        for (var other : List.of(
                new OrderScope(UUID.randomUUID(), branch, actor, owner.role()),
                new OrderScope(tenant, UUID.randomUUID(), actor, owner.role()))) {
            assertThat(as(other, () -> report.list(null, null, null, null, 0)).entries()).isEmpty();
        }
    }

    @Test
    void posCancellationWaitsForKitchenReceiptAndRejectsStateRaces() throws Exception {
        var sent = send(add(create(UUID.randomUUID()))).order();
        var id = sent.orderId();
        var item = sent.items().getFirst().orderItemId();
        var part = sent.batches().getFirst().parts().getFirst().partId();
        owners.currentCounter = owners.activeCounter = UUID.randomUUID();
        owners.preparation = List.of(new SentItemChange.Fact(part, SentItemChange.State.QUEUED));
        var action = "items/" + item + "/cancel";
        var input = Map.of("reason", "INPUT_ERROR", "expected", owners.preparation);
        var worker = app.getBean(OrderOutbox.class);
        var pending = lifecycleResult(lifecycleHttp(id, action, sent.version(), "pending", input, scope));
        assertThat(pending.order().holdsTable()).isTrue();
        assertThat(as(scope, () -> service.get(id).status())).isEqualTo(Order.Status.PENDING);
        assertThat(lifecycleHttp(id, action, sent.version(), "duplicate", input, scope).statusCode()).isEqualTo(409);
        var stale = cancellationLease(worker, pending.operationId());
        assertThat(stale.payload()).contains("expectedPartStates", part.toString(), "QUEUED");
        assertThat(as(scope, () -> worker.complete(stale, "PREPARATION_CHANGED"))).isTrue();
        assertThat(as(scope, () -> service.get(id).holdsTable())).isTrue();
        owners.preparation = List.of(new SentItemChange.Fact(part, SentItemChange.State.DONE));
        assertThat(lifecycleHttp(id, action, sent.version(), "changed", input, scope).statusCode()).isEqualTo(409);
        var done = Map.of("reason", "INPUT_ERROR", "expected", owners.preparation);
        assertThat(lifecycleHttp(id, action, sent.version(), "pin-required", done, scope).statusCode()).isEqualTo(403);
        owners.preparation = List.of(new SentItemChange.Fact(part, SentItemChange.State.QUEUED));
        var edit = Map.of("reason", "INPUT_ERROR", "expected", owners.preparation,
                "quantity", 2, "note", "no ice");
        var replacement = lifecycleResult(lifecycleHttp(id, action, sent.version(), "edit", edit, scope));
        var editLease = cancellationLease(worker, replacement.operationId());
        assertThat(as(scope, () -> worker.complete(editLease, null))).isTrue();
        var edited = as(scope, () -> service.get(id));
        assertThat(edited.holdsTable()).isTrue();
        assertThat(edited.items()).anyMatch(row -> row.status() == Order.Progress.DRAFT
                && row.quantity() == 2 && "no ice".equals(row.note()));
        var next = send(add(create(UUID.randomUUID()))).order();
        var nextId = next.orderId();
        var nextItem = next.items().getFirst().orderItemId();
        var nextPart = next.batches().getFirst().parts().getFirst().partId();
        owners.preparation = List.of(new SentItemChange.Fact(nextPart, SentItemChange.State.QUEUED));
        var cancel = "items/" + nextItem + "/cancel";
        var body = Map.of("reason", "INPUT_ERROR", "expected", owners.preparation);
        var accepted = lifecycleResult(lifecycleHttp(nextId, cancel, next.version(), "fresh", body, scope));
        var leased = cancellationLease(worker, accepted.operationId());
        assertThat(as(scope, () -> worker.complete(leased, null))).isTrue();
        assertThat(as(scope, () -> worker.complete(leased, null))).isFalse();
        String history = schema + ".order_outbox";
        assertThatThrownBy(() -> root.update("UPDATE " + history + " SET payload='{}' WHERE event_id=?",
                leased.eventId())).hasMessageContaining("Order cancellation history is immutable");
        assertThatThrownBy(() -> root.update("DELETE FROM " + history + " WHERE event_id=?",
                leased.eventId())).hasMessageContaining("Order cancellation history is immutable");
        assertThatThrownBy(() -> root.update("UPDATE " + history + " SET acknowledged_at=NULL WHERE event_id=?",
                leased.eventId())).hasMessageContaining("Order activity is immutable");
        assertThat(as(scope, () -> service.get(nextId).holdsTable())).isFalse();
        assertThat(as(scope, () -> service.get(nextId).status())).isEqualTo(Order.Status.CANCELLED);
        assertThat(lifecycleResult(lifecycleHttp(nextId, cancel, next.version(), "fresh", body, scope)))
                .isEqualTo(accepted);
    }

    private OrderOutbox.Leased cancellationLease(OrderOutbox worker, UUID event) {
        for (int n = 0; n < 15; n++) {
            var row = as(scope, worker::claim);
            assertThat(row).isNotNull();
            if (row.eventId().equals(event)) {
                return row;
            }
            as(scope, () -> worker.complete(row, null));
        }
        throw new AssertionError("Missing cancellation");
    }

    @Test
    void onlyFinalUnpaidCancellationReleasesTableAndReplayCannotReleaseNextClaim() {
        var table = UUID.randomUUID();
        var sent = send(add(add(create(table)))).order();
        var id = sent.orderId();
        var input = new CancelItemInput("INPUT_ERROR");
        var first = sent.items().getFirst().orderItemId();
        var last = sent.items().getLast().orderItemId();
        var partial = as(scope, () -> service.cancelItem(id, first, sent.version(), "cancel-first", input));
        assertThat(partial.order().holdsTable()).isTrue();
        assertThat(partial.order().status()).isEqualTo(Order.Status.PENDING);
        var result = as(scope, () -> service.cancelItem(id, last, partial.order().version(), "cancel-last", input));
        assertThat(result.order().status()).isEqualTo(Order.Status.CANCELLED);
        assertThat(result.order().holdsTable()).isFalse();
        assertThat(as(scope, () -> repository.get(id).order().holdsTable())).isFalse();
        var next = create(table);
        assertThat(as(scope, () -> service.cancelItem(id, last, partial.order().version(), "cancel-last", input)))
                .isEqualTo(result);
        assertThat(as(scope, () -> repository.get(next.order().orderId()).order().holdsTable())).isTrue();
        assertThat(root.queryForObject("select count(*) from " + schema
                + ".order_outbox where order_id=? and target='TABLE' and payload->>'status'='AVAILABLE'",
                Integer.class, id)).isEqualTo(1);
    }

    @Test
    void cancellationOutboxIdentifiesSentPartsAndKeepsDraftCompatibility() {
        var sent = send(add(create(UUID.randomUUID()))).order();
        var draft = add(create(UUID.randomUUID())).order();
        for (var order : List.of(sent, draft)) {
            UUID line = order.items().getFirst().orderItemId();
            as(scope, () -> service.cancelItem(order.orderId(), line, order.version(),
                    "cancel-" + order.orderId(), new CancelItemInput("INPUT_ERROR")));
            var storedParts = root.queryForList("select part_id::text from " + schema
                    + ".order_send_parts where order_id=? and order_item_id=?", String.class, order.orderId(), line);
            var payload = json.readTree(root.queryForObject("select payload::text from " + schema
                    + ".order_outbox where order_id=? and payload->>'action'='ITEM_CANCELLED'",
                    String.class, order.orderId()));
            var expected = payload.path("expectedPartIds").valueStream().map(value -> value.asText()).toList();
            assertThat(expected).containsExactlyInAnyOrderElementsOf(storedParts);
            if (order == sent) {
                assertThat(expected).hasSize(1);
            } else {
                assertThat(expected).isEmpty();
            }
        }
    }

    private void assertApprovalActivity(
            OrderActivity.Action action, UUID approval, UUID reviewer, UUID order, UUID line, UUID device) {
        var report = new OrderActivity(transactions);
        var owner = role(OrderScope.Role.OWNER);
        var entries = as(owner, () -> report.list(reviewer, action, null, null, 0)).entries();
        assertThat(entries).hasSize(1);
        var entry = entries.getFirst();
        assertThat(entry.eventKey()).isEqualTo(action + "-" + approval);
        assertThat(entry.actorId()).isEqualTo(reviewer);
        assertThat(entry.requesterId()).isEqualTo(actor);
        assertThat(entry.resourceId()).isEqualTo(order);
        assertThat(entry.detailId()).isEqualTo(line);
        assertThat(entry.deviceId()).isEqualTo(device);
        var outside = new OrderScope(tenant, UUID.randomUUID(), owner.userId(), OrderScope.Role.OWNER);
        assertThat(as(outside, () -> report.list(null, action, null, null, 0)).entries()).isEmpty();
    }

    private UUID consumeItemApproval(OrderScope user, UUID id, ItemApprovals.Binding binding) {
        return as(user, () -> transactions.write(sql -> ItemApprovals.consume(sql, id, binding)));
    }

    @Test
    void itemApprovalIsScopedBoundExpiresAndCanOnlyCommitOnce() {
        var id = UUID.randomUUID();
        var order = UUID.randomUUID();
        var line = UUID.randomUUID();
        var device = UUID.randomUUID();
        var reviewer = UUID.randomUUID();
        var reason = Reason.INPUT_ERROR;
        var hash = "f".repeat(64);
        var change = new ItemApprovals.Binding(order, 3, line, device, reason, hash);
        assertThatThrownBy(() -> as(scope, () -> transactions.write(
                sql -> ItemApprovals.issue(sql, id, actor, change))))
                .hasMessage("INDEPENDENT_APPROVER_REQUIRED");
        var permit = as(scope, () -> transactions.write(
                sql -> ItemApprovals.issue(sql, id, reviewer, change)));
        assertThat(permit.approvalId()).isEqualTo(id);
        for (var mismatch : List.of(
                new ItemApprovals.Binding(UUID.randomUUID(), 3, line, device, reason, hash),
                new ItemApprovals.Binding(order, 4, line, device, reason, hash),
                new ItemApprovals.Binding(order, 3, UUID.randomUUID(), device, reason, hash),
                new ItemApprovals.Binding(order, 3, line, UUID.randomUUID(), reason, hash),
                new ItemApprovals.Binding(order, 3, line, device, Reason.OTHER, hash),
                new ItemApprovals.Binding(order, 3, line, device, reason, "e".repeat(64)))) {
            assertThatThrownBy(() -> consumeItemApproval(scope, id, mismatch)).hasMessage("ITEM_APPROVAL_INVALID");
        }
        for (var other : List.of(
                new OrderScope(UUID.randomUUID(), branch, actor, scope.role()),
                new OrderScope(tenant, UUID.randomUUID(), actor, scope.role()),
                new OrderScope(tenant, branch, reviewer, scope.role()))) {
            assertThatThrownBy(() -> consumeItemApproval(other, id, change)).hasMessage("ITEM_APPROVAL_INVALID");
        }
        assertThatThrownBy(() -> as(scope, () -> transactions.write(sql -> {
            ItemApprovals.consume(sql, id, change);
            throw new IllegalStateException("rollback");
        }))).hasMessage("rollback");
        assertThat(consumeItemApproval(scope, id, change)).isEqualTo(reviewer);
        assertThatThrownBy(() -> consumeItemApproval(scope, id, change)).hasMessage("ITEM_APPROVAL_INVALID");
        assertApprovalActivity(OrderActivity.Action.ITEM_APPROVAL, id, reviewer, order, line, device);
        var old = UUID.randomUUID();
        assertThatThrownBy(() -> root.update("UPDATE " + schema
                + ".order_item_approvals SET approved_at=now()-interval '5 minutes' WHERE approval_id=?", id))
                .hasMessageContaining("Order activity is immutable");
        assertThat(root.update("INSERT INTO " + schema + ".order_item_approvals "
                + "(tenant_id,branch_id,approval_id,order_id,version,item_id,device_id,requester_id,"
                + "approver_id,reason_code,fingerprint,approved_at) "
                + "SELECT tenant_id,branch_id,?,order_id,version,item_id,device_id,requester_id,"
                + "approver_id,reason_code,fingerprint,now()-interval '5 minutes' FROM " + schema
                + ".order_item_approvals WHERE approval_id=?", old, id)).isOne();
        assertThatThrownBy(() -> consumeItemApproval(scope, old, change)).hasMessage("ITEM_APPROVAL_INVALID");
    }

    @Test
    void discountGrantConsumptionRollsBackAndCannotBeRepeatedOrExpired() {
        var grant = new DiscountApprovals.Grant(UUID.randomUUID(), UUID.randomUUID(), 2,
                UUID.randomUUID(), UUID.randomUUID(), "d".repeat(64), Instant.now());
        assertThatThrownBy(() -> as(scope, () -> transactions.write(sql -> {
            DiscountApprovals.consume(sql, grant);
            throw new IllegalStateException("rollback");
        }))).hasMessage("rollback");
        as(scope, () -> transactions.write(sql -> {
            DiscountApprovals.consume(sql, grant);
            return null;
        }));
        assertThatThrownBy(() -> as(scope, () -> transactions.write(sql -> {
            DiscountApprovals.consume(sql, grant);
            return null;
        }))).hasMessage("DISCOUNT_APPROVAL_INVALID");
        assertApprovalActivity(OrderActivity.Action.DISCOUNT_APPROVAL, grant.id(), grant.approverId(),
                grant.orderId(), null, grant.deviceId());
        var expired = new DiscountApprovals.Grant(UUID.randomUUID(), grant.orderId(), grant.version(),
                grant.deviceId(), grant.approverId(), grant.fingerprint(), Instant.now().minusSeconds(301));
        assertThatThrownBy(() -> as(scope, () -> transactions.write(sql -> {
            DiscountApprovals.consume(sql, expired);
            return null;
        }))).hasMessage("DISCOUNT_APPROVAL_INVALID");
        var outside = new OrderScope(tenant, UUID.randomUUID(), actor, scope.role());
        Long visible = as(outside, () -> transactions.read(sql -> sql.queryForObject(
                "SELECT count(*) FROM order_discount_approval_uses", Long.class)));
        assertThat(visible).isZero();
    }

    @Test
    void tableReservationsProtectArrivalsAndPurgeContactsInBranchScope() throws Exception {
        var bookings = app.getBean(TableReservations.class);
        owners.currentCounter = owners.activeCounter = UUID.randomUUID();
        var guestTable = UUID.randomUUID();
        var dish = Map.of("variant", UUID.randomUUID(), "name", "Private dish", "price", 100, "groups", List.of());
        var menu = Map.of("tableId", guestTable, "shiftId", shift, "dishes", List.of(dish));
        var invite = orderHttp("guest-tables", 0, "invite", menu, scope, "POST");
        assertThat(invite.statusCode()).isEqualTo(200);
        var token = json.readTree(invite.body()).at("/data/invite").asText();
        var visit = Map.of("invite", token, "device", UUID.randomUUID(), "requestQr", false);
        assertThat(orderHttp("guest-entry", 0, "visit", visit, scope, "POST").statusCode()).isEqualTo(200);
        var another = Map.of("invite", token, "device", UUID.randomUUID(), "requestQr", false);
        var refused = orderHttp("guest-entry", 0, "visit", another, scope, "POST");
        assertThat(refused.statusCode()).isEqualTo(403);
        assertThat(refused.body()).doesNotContain("Private dish");
        String accept = "guest-tables/" + json.readTree(invite.body()).at("/data/orderId").asText() + "/accept";
        var cashier = new OrderScope(UUID.randomUUID(), branch, UUID.randomUUID(), OrderScope.Role.CASHIER);
        var rejected = orderHttp(accept, 0, "foreign-accept", null, cashier, "POST");
        assertThat(rejected.statusCode()).isEqualTo(404);
        assertThat(rejected.body()).doesNotContain("Private dish");
        assertThat(orderHttp(accept, 0, "accept", null, scope, "POST").statusCode()).isEqualTo(200);
        owners.currentCounter = owners.activeCounter = null;
        var table = UUID.randomUUID();
        var now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        var manager = role(OrderScope.Role.MANAGER);
        var waiter = role(OrderScope.Role.WAITER);
        var config = new TableReservations.ReservationWindow(10, 15);
        assertThatThrownBy(() -> as(scope, () -> bookings.configure(config))).hasMessage("FORBIDDEN");
        as(manager, () -> bookings.configure(config));
        var request = new TableReservations.ReserveTable(
                UUID.randomUUID(), table, now.plusSeconds(300), 3, "QA guest", "0900000000");
        assertThat(orderHttp("reservations", 0, "reserve", request, waiter, "POST").statusCode()).isEqualTo(200);
        var held = as(waiter, () -> bookings.reserve(request));
        assertThat(held.holding()).isTrue();
        assertThat(as(waiter, () -> bookings.reserve(request))).isEqualTo(held);
        var foreign = new OrderScope(UUID.randomUUID(), branch, UUID.randomUUID(), OrderScope.Role.WAITER);
        String path = "reservations/" + held.reservationId();
        for (String method : List.of("GET", "DELETE")) {
            var denied = orderHttp(path, 0, UUID.randomUUID().toString(), null, foreign, method);
            assertThat(denied.statusCode()).as(method).isIn(403, 404);
            assertThat(denied.body()).doesNotContain("QA guest", "0900000000");
        }
        var visible = orderHttp(path, 0, "get-owned", null, waiter, "GET");
        assertThat(visible.statusCode()).isEqualTo(200);
        assertThat(visible.body()).contains("QA guest");
        var list = orderHttp("reservations", 0, "list-foreign", null, foreign, "GET");
        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(list.body()).doesNotContain(held.reservationId().toString(), "QA guest");
        var second = new OrderScope(foreign.tenantId(), branch, foreign.userId(), OrderScope.Role.MANAGER);
        var settings = orderHttp("reservations/window", 0, "other-window",
                new TableReservations.ReservationWindow(5, 10), second, "PUT");
        assertThat(settings.statusCode()).isEqualTo(200);
        var original = orderHttp("reservations/window", 0, "window", null, manager, "GET");
        assertThat(original.statusCode()).isEqualTo(200);
        assertThat(json.readTree(original.body()).path("data")).isEqualTo(json.valueToTree(config));
        var other = new OrderScope(tenant, UUID.randomUUID(), actor, OrderScope.Role.WAITER);
        assertThat(as(other, bookings::list)).isEmpty();
        assertThatThrownBy(() -> as(other, () -> bookings.detail(held.reservationId())))
                .hasMessage("RESERVATION_NOT_FOUND");
        assertThatThrownBy(() -> as(manager, () -> bookings.detail(held.reservationId()))).hasMessage("FORBIDDEN");
        assertThatThrownBy(() -> create(table)).hasMessage("TABLE_RESERVED");
        assertThatThrownBy(() -> as(scope, () -> bookings.reserve(
                new TableReservations.ReserveTable(UUID.randomUUID(), table,
                        now.plusSeconds(500), 1, "QA", "0900000000")))).hasMessage("RESERVATION_OVERLAP");
        var input = new Create(UUID.randomUUID(), shift, table, Order.Source.POS, Order.Type.DINE_IN, held.reservationId());
        var key = UUID.randomUUID().toString();
        var creation = orderHttp("", 0, key, input, scope, "POST");
        assertThat(creation.statusCode()).isEqualTo(201);
        var arrived = as(scope, () -> service.create(key, input));
        assertThat(as(scope, () -> service.create(key, input)).order().orderId()).isEqualTo(arrived.order().orderId());
        assertThat(as(scope, bookings::list)).doesNotContain(held);
        var next = as(scope, () -> bookings.reserve(new TableReservations.ReserveTable(
                UUID.randomUUID(), table, now.plusSeconds(400), 1, "QA", "0900000000")));
        assertThat(next.occupied()).isTrue();
        as(waiter, () -> {
            bookings.cancel(next.reservationId());
            return true;
        });
        var later = as(scope, () -> bookings.reserve(new TableReservations.ReserveTable(
                UUID.randomUUID(), table, now.plusSeconds(6000), 1, "QA", "0900000000")));
        assertThat(later.holding()).isFalse();
        as(scope, () -> transactions.write(sql -> sql.update("""
                UPDATE table_reservations SET appointment=appointment-interval '1 day',
                starts_at=starts_at-interval '1 day', ends_at=ends_at-interval '1 day' WHERE reservation_id=?
                """, later.reservationId())));
        bookings.expire();
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema +
                ".table_reservations WHERE table_id=? AND state<>'HELD' AND guest_name IS NULL AND phone IS NULL",
                Integer.class, table)).isEqualTo(3);
    }

    @Test
    void fullPaymentHttpPreservesClaimAndCommittedTableProjection() throws Exception {
        var table = UUID.randomUUID();
        var ready = add(create(table));
        var before = as(scope, () -> repository.get(ready.order().orderId()));
        var response = lifecycleHttp(ready.order().orderId(), "pay", ready.order().version(),
                "claim-full-pay", new PaymentInput("CASH", ready.order().balanceDue(), null), scope);
        assertThat(response.statusCode()).isEqualTo(200);
        var paid = json.readValue(json.readTree(response.body()).path("data").toString(), Result.class);
        var committed = as(scope, () -> repository.get(ready.order().orderId()));
        var event = root.queryForObject("SELECT payload::text FROM " + schema
                + ".order_outbox WHERE target='TABLE' AND operation_id=?", String.class, paid.operationId());
        boolean duplicateBlocked = false;
        try {
            create(table);
        } catch (OrderFailure failure) {
            assertThat(failure.code()).isEqualTo("ORDER_OR_TABLE_ALREADY_CLAIMED");
            duplicateBlocked = true;
        }
        System.out.println("AR50_EFFECT " + json.writeValueAsString(Map.of(
                "holdsTable", committed.order().holdsTable(), "claimEpoch", committed.claimEpoch(),
                "beforeEpoch", before.claimEpoch(), "duplicateCreateBlocked", duplicateBlocked,
                "tableEvent", json.readTree(event), "paymentCount", count("order_payments"))));
        assertThat(committed.order().holdsTable()).isTrue();
        assertThat(committed.claimEpoch()).isEqualTo(before.claimEpoch());
        assertThat(duplicateBlocked).isTrue();
        assertThat(json.readTree(event).path("status").asText()).isEqualTo("OCCUPIED");
        assertThat(paid.order().status()).isEqualTo(Order.Status.PAID);
    }

    @Test
    void partialFinalPaymentsAndLostResponseReplayKeepClaimUntilControlledRelease() throws Exception {
        var table = UUID.randomUUID();
        var ready = add(create(table));
        UUID id = ready.order().orderId();
        long epoch = as(scope, () -> repository.get(id).claimEpoch());
        var partialBody = new PaymentInput("CASH", BigDecimal.ONE, "partial");
        var partialResponse = lifecycleHttp(id, "pay", ready.order().version(), "partial-claim", partialBody, scope);
        var partial = lifecycleResult(partialResponse);
        assertThat(partial.order().holdsTable()).isTrue();
        var finalBody = new PaymentInput("CARD", partial.order().balanceDue(), "final");
        var finalResponse = lifecycleHttp(id, "pay", partial.order().version(), "final-claim", finalBody, scope);
        var paid = lifecycleResult(finalResponse);
        assertThat(paid.order().holdsTable()).isTrue();
        var paidStored = as(scope, () -> repository.get(id));
        assertThat(paidStored.claimEpoch()).isEqualTo(epoch);
        var money = paidStored.order().paidSnapshot();
        var payments = paidStored.order().payments();
        var sent = send(paid);
        var serving = as(scope, () -> repository.get(id));
        for (var item : serving.order().items()) {
            serving.order().progress(item.orderItemId(), Order.Progress.IN_PROGRESS);
            serving.order().progress(item.orderItemId(), Order.Progress.DONE);
            serving.order().progress(item.orderItemId(), Order.Progress.SERVED);
        }
        var served = as(scope, () -> repository.save(serving, sent.order().version()));
        assertThat(served.order().completed()).isTrue();
        assertThat(served.order().holdsTable()).isTrue();
        assertThat(served.order().paidSnapshot()).isEqualTo(money);
        int releaseVersion = served.version();
        assertThatThrownBy(() -> create(table)).hasMessage("ORDER_OR_TABLE_ALREADY_CLAIMED");
        assertThat(root.queryForList("SELECT payload->>'status' FROM " + schema
                + ".order_outbox WHERE target='TABLE' AND order_id=?", String.class, id))
                .containsOnly("OCCUPIED");

        var releaseResponse = lifecycleHttp(id, "release-table", releaseVersion, "controlled-release", null, scope);
        var released = lifecycleResult(releaseResponse);
        assertThat(released.order().holdsTable()).isFalse();
        var releasedStored = as(scope, () -> repository.get(id));
        assertThat(releasedStored.claimEpoch()).isEqualTo(epoch + 1);
        assertThat(releasedStored.order().paidSnapshot()).isEqualTo(money);
        assertThat(releasedStored.order().payments()).containsExactlyElementsOf(payments);
        int events = count("order_outbox");
        int operations = count("order_operations");
        var persistedResponses = root.queryForList("SELECT response::text FROM " + schema
                + ".order_operations WHERE order_id=? ORDER BY idempotency_key", String.class, id);
        // ApiResponse.timestamp is per HTTP delivery; the persisted application result is replayed.
        assertThat(lifecycleResult(lifecycleHttp(id, "release-table", releaseVersion, "controlled-release", null, scope)))
                .isEqualTo(released);
        assertThat(lifecycleResult(lifecycleHttp(id, "pay", partial.order().version(), "final-claim", finalBody, scope)))
                .isEqualTo(paid); // Replay is historical, not a claim reacquisition.
        assertThat(lifecycleResult(lifecycleHttp(id, "pay", ready.order().version(), "partial-claim", partialBody, scope)))
                .isEqualTo(partial);
        assertThat(root.queryForList("SELECT response::text FROM " + schema
                + ".order_operations WHERE order_id=? ORDER BY idempotency_key", String.class, id))
                .containsExactlyElementsOf(persistedResponses);
        assertThat(as(scope, () -> repository.get(id).order().holdsTable())).isFalse();
        assertThat(count("order_outbox")).isEqualTo(events);
        assertThat(count("order_operations")).isEqualTo(operations);
        assertThat(count("order_payments")).isEqualTo(2);
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                + ".order_outbox WHERE target='CASHFLOW'", Integer.class)).isEqualTo(2);
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                + ".order_outbox WHERE target='INVENTORY' AND order_id=?", Integer.class, id))
                .isZero();
        assertThat(root.queryForObject("SELECT payload->>'status' FROM " + schema
                + ".order_outbox WHERE target='TABLE' AND order_id=? ORDER BY created_at DESC LIMIT 1",
                String.class, id)).isEqualTo("AVAILABLE");
        var next = create(table);
        assertThat(as(scope, () -> repository.get(next.order().orderId()).claimEpoch())).isGreaterThan(epoch + 1);
        System.out.println("AR50_RELEASE " + json.writeValueAsString(Map.of(
                "paymentCount", 2, "epochBefore", epoch, "epochReleased", releasedStored.claimEpoch(),
                "historicalReplaysUnchanged", true, "nextClaimHeld", next.order().holdsTable())));
    }

    @Test
    void twoEmptyTablePreviewsCannotClaimTheSameDestination() throws Exception {
        var a = add(create(UUID.randomUUID())).order();
        var b = add(create(UUID.randomUUID())).order();
        var destination = UUID.randomUUID();
        var command = Map.of("targetTableId", destination);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> lifecycleHttp(
                    a.orderId(), "move-table", a.version(), "move-one", command, scope));
            var second = executor.submit(() -> lifecycleHttp(
                    b.orderId(), "move-table", b.version(), "move-two", command, scope));
            assertThat(List.of(first.get().statusCode(), second.get().statusCode()))
                    .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                + ".orders WHERE holds_table AND table_id=?", Integer.class, destination)).isOne();
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                + ".order_operations WHERE table_action->>'kind'='MOVE_TABLE'", Integer.class)).isOne();
    }

    @Test
    void waiterCannotCancelSentItemsEvenBeforeKitchenProgressReachesOrder() throws Exception {
        var order = send(add(create(UUID.randomUUID()))).order();
        var itemId = order.items().getFirst().orderItemId();
        int outbox = count("order_outbox");
        var denied = lifecycleHttp(order.orderId(), "items/" + itemId + "/cancel",
                order.version(), "waiter-cancel", new CancelItemInput("CUSTOMER_REQUEST"),
                role(OrderScope.Role.WAITER));
        assertThat(denied.statusCode()).isEqualTo(403);
        assertThat(count("order_outbox")).isEqualTo(outbox);
        assertThat(as(scope, () -> repository.get(order.orderId()).version())).isEqualTo(order.version());
    }

    @Test
    void sentLinesMoveAndMergeWithoutNewProductionPartsOrCharges() throws Exception {
        var ready = send(add(add(create(UUID.randomUUID()))));
        var original = ready.order();
        var id = original.orderId();
        var line = original.items().getFirst();
        var target = UUID.randomUUID();
        var input = new SplitOrderInput(target, List.of(line.orderItemId()), UUID.randomUUID());
        var waiter = new OrderScope(tenant, branch, actor, OrderScope.Role.WAITER);
        int parts = count("order_send_parts");
        assertThat(lifecycleHttp(id, "split", original.version(), "no-bill", input, waiter).statusCode())
                .isEqualTo(403);
        var moved = lifecycleResult(lifecycleHttp(id, "move-items", original.version(), "move", input, waiter));
        assertThat(lifecycleResult(lifecycleHttp(id, "move-items", original.version(), "move", input, waiter)))
                .isEqualTo(moved);
        var other = as(scope, () -> repository.get(target));
        assertThat(other.order().items()).containsExactly(line);
        assertThat(other.order().batches().getFirst().batchId())
                .isEqualTo(original.batches().getFirst().batchId());
        assertThat(other.order().batches().getFirst().parts()).hasSize(1);
        assertThat(moved.order().items()).hasSize(1);
        assertThat(other.order().finalPayable().add(moved.order().finalPayable()))
                .isEqualByComparingTo(original.finalPayable());
        assertThat(lifecycleHttp(target, "merge", other.version(), "no-merge", new MergeOrderInput(id), waiter)
                .statusCode()).isEqualTo(403);
        var joined = lifecycleResult(lifecycleHttp(target, "merge", other.version(),
                "join", new MergeOrderInput(id), scope));
        assertThat(joined.order().items()).containsExactlyInAnyOrderElementsOf(original.items());
        assertThat(joined.order().finalPayable()).isEqualByComparingTo(original.finalPayable());
        assertThat(as(scope, () -> repository.get(target)).order().holdsTable()).isFalse();
        assertThat(count("order_send_parts")).isEqualTo(parts);
        assertThat(count("order_payments")).isZero();
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                + ".order_operations WHERE table_action->>'actor'=?", Integer.class, actor.toString()))
                .isEqualTo(2);
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                + ".order_outbox WHERE payload->>'action'='TABLE_MOVED' AND payload->>'orderItemId'=?",
                Integer.class, line.orderItemId().toString())).isEqualTo(2);
    }

    @Test
    void draftSplitRequiresVacantTableAndAnUnpaidSource() throws Exception {
        var start = add(add(create(UUID.randomUUID()))).order();
        var lines = List.of(start.items().getFirst().orderItemId());
        var occupied = create(UUID.randomUUID()).order();
        var rejected = new SplitOrderInput(UUID.randomUUID(), lines, occupied.tableId());
        assertThat(lifecycleHttp(start.orderId(), "split", start.version(), "occupied", rejected, scope)
                .statusCode()).isEqualTo(409);
        var target = UUID.randomUUID();
        var input = new SplitOrderInput(target, lines, UUID.randomUUID());
        var result = lifecycleResult(lifecycleHttp(start.orderId(), "split", start.version(), "ok", input, scope));
        assertThat(result.order().items()).hasSize(1);
        var moved = as(scope, () -> repository.get(target)).order();
        assertThat(moved.items()).containsExactly(start.items().getFirst());
        assertThat(moved.holdsTable()).isTrue();
        assertThat(count("order_send_parts")).isZero();
    }

    @Test
    void equalBillsAreIndependentAtomicAndKeepTheOriginalOrder() throws Exception {
        var ready = add(create(UUID.randomUUID()));
        var order = ready.order();
        var id = order.orderId();
        var total = order.finalPayable();
        var input = Map.of("people", 3, "total", total);
        var waiter = new OrderScope(tenant, branch, actor, OrderScope.Role.WAITER);
        var foreign = new OrderScope(tenant, UUID.randomUUID(), actor, OrderScope.Role.CASHIER);
        int v = order.version();
        assertThat(lifecycleHttp(id, "equal-bills", v, "waiter", input, waiter).statusCode())
                .isEqualTo(403);
        assertThat(lifecycleHttp(id, "equal-bills", v, "foreign", input, foreign).statusCode())
                .isEqualTo(404);
        assertThat(lifecycleHttp(id, "equal-bills", v, "wrong-preview",
                Map.of("people", 3, "total", total.add(BigDecimal.ONE)), scope).statusCode())
                .isEqualTo(409);
        var split = lifecycleResult(lifecycleHttp(id, "equal-bills", v, "confirm", input, scope));
        assertThat(lifecycleResult(lifecycleHttp(id, "equal-bills", v, "confirm", input, scope)))
                .isEqualTo(split);
        assertThat(split.order().items()).isEqualTo(order.items());
        var qr = app.getBean(VietQrPaymentService.class);
        assertThatThrownBy(() -> as(scope, () -> qr.create(id, "too-soon")))
                .hasMessage("VIETQR_REQUIRES_LAST_BILL");
        int next = split.order().version();
        assertThat(lifecycleHttp(id, "pay", next, "missing",
                new PaymentInput("CASH", BigDecimal.ONE, null), scope).statusCode()).isEqualTo(409);
        var plan = new EqualBills(total, 3);
        var first = new PaymentInput("CARD", BigDecimal.ONE, "card-3", null, 3);
        var partial = lifecycleResult(lifecycleHttp(id, "pay", next, "card", first, scope));
        assertThat(lifecycleResult(lifecycleHttp(id, "pay", next, "card", first, scope)))
                .isEqualTo(partial);
        int after = partial.order().version();
        assertThat(lifecycleHttp(id, "equal-bills", after, "reallocate", input, scope).statusCode())
                .isEqualTo(409);
        assertThat(lifecycleHttp(id, "pay", after, "overflow",
                new PaymentInput("CASH", plan.amount(3), null, null, 3), scope).statusCode())
                .isEqualTo(409);
        assertThat(count("order_payments")).isOne();
        var third = lifecycleResult(lifecycleHttp(id, "pay", after, "finish-third",
                new PaymentInput("OTHER", plan.amount(3).subtract(BigDecimal.ONE), "wallet", null, 3), scope));
        var second = lifecycleResult(lifecycleHttp(id, "pay", third.order().version(), "finish-second",
                new PaymentInput("CASH", plan.amount(2), null, null, 2), scope));
        assertThat(second.order().balanceDue()).isEqualByComparingTo(plan.amount(1));
        assertThat(BillAllocation.lastBill(as(scope, () -> service.bills(id)))).isOne();
        var closed = lifecycleResult(lifecycleHttp(id, "pay", second.order().version(), "finish-first",
                new PaymentInput("CASH", plan.amount(1), null, null, 1), scope));
        assertThat(closed.order().status()).isEqualTo(Order.Status.PAID);
        assertThat(closed.order().items()).isEqualTo(order.items());
        assertThat(as(scope, () -> service.bills(id)).paid())
                .containsExactlyInAnyOrderEntriesOf(Map.of(1, plan.amount(1), 2, plan.amount(2), 3, plan.amount(3)));
        assertThat(count("order_payments")).isEqualTo(4);
        assertThat(root.queryForObject("SELECT COUNT(*) FROM " + schema
                + ".order_outbox WHERE target='CASHFLOW' AND order_id=?", Integer.class, id))
                .isEqualTo(4);
    }

    @Test
    void ownerSalesMatchSealedShiftWithoutDuplicatingSplitReceipts() throws Exception {
        var draft = add(create(UUID.randomUUID())).order();
        var id = draft.orderId();
        var first = lifecycleResult(lifecycleHttp(id, "pay", draft.version(), "first",
                new PaymentInput("CASH", BigDecimal.ONE, null), scope)).order();
        var paid = lifecycleResult(lifecycleHttp(id, "pay", first.version(), "second",
                new PaymentInput("CARD", first.balanceDue(), "report-card"), scope)).order();
        var report = app.getBean(SalesReport.class);
        var owner = new OrderScope(tenant, branch, actor, OrderScope.Role.OWNER);
        var other = new OrderScope(tenant, UUID.randomUUID(), actor, OrderScope.Role.OWNER);
        var day = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        assertThatThrownBy(() -> as(scope, () -> report.read(day, day))).hasMessage("OWNER_REQUIRED");
        assertThat(as(other, () -> report.read(day, day)).rows()).isEmpty();
        assertThat(as(owner, () -> report.read(day.minusDays(2), day.minusDays(1))).rows()).isEmpty();
        var gate = app.getBean(OrderShiftSeal.class);
        assertThatThrownBy(() -> as(scope, () -> gate.seal(shift))).hasMessage("SHIFT_ORDERS_PENDING");
        var worker = new OrderOutbox(transactions, new OrderJobExecutor(tenant + ":" + branch), owners, "", 2);
        for (int i = 0; i < 10; i++) {
            var event = as(scope, worker::claim);
            if (event == null) {
                break;
            }
            assertThat(as(scope, () -> worker.complete(event, null))).isTrue();
        }
        var sealed = as(scope, () -> gate.seal(shift));
        var rows = as(owner, () -> report.read(day, day)).rows();
        assertThat(rows.stream().filter(r -> "METHOD".equals(r.dimension()))).hasSize(2);
        for (String key : List.of("DAY", "SHIFT", "TYPE", "ITEM", "CATEGORY", "STAFF", "HOUR", "METHOD")) {
            var total = rows.stream().filter(r -> key.equals(r.dimension()))
                    .map(r -> r.amount()).reduce(BigDecimal.ZERO, BigDecimal::add);
            assertThat(total).as(key).isEqualByComparingTo(sealed.cash().add(sealed.card()));
            assertThat(total).isEqualByComparingTo(paid.finalPayable());
        }
    }

    @Test
    void configuredWindowRequiresIndependentOwnerApprovalBeforeAnyOutflow() throws Exception {
        var draft = add(create(UUID.randomUUID())).order();
        UUID id = draft.orderId();
        var paid = lifecycleResult(lifecycleHttp(id, "pay", draft.version(), "paid",
                new PaymentInput("CASH", draft.finalPayable(), null), scope)).order();
        var manager = new OrderScope(tenant, branch, UUID.randomUUID(), OrderScope.Role.MANAGER);
        var owner = new OrderScope(tenant, branch, UUID.randomUUID(), OrderScope.Role.OWNER);
        assertThat(as(manager, () -> service.get(id)).refundApprovalRequired()).isFalse();
        var field = OrderService.class.getDeclaredField("refundWindowMinutes");
        field.setAccessible(true);
        int window = field.getInt(service);
        try {
            field.setInt(service, 0);
            assertThat(as(manager, () -> service.get(id)).refundApprovalRequired()).isTrue();
            var missing = lifecycleHttp(id, "refund", paid.version(), "expired", Map.of("reason", "Late"), manager);
            assertThat(missing.statusCode()).isEqualTo(403);
            assertThat(missing.body()).contains("REFUND_OWNER_REQUIRED");
            var self = lifecycleHttp(id, "refund", paid.version(), "self",
                    Map.of("reason", "Late", "ownerPin", "1234"), owner);
            assertThat(self.statusCode()).isEqualTo(403);
            assertThat(self.body()).doesNotContain("1234");
            assertThat(count("order_refunds")).isZero();
            assertThat(count("order_refund_approval_uses")).isZero();
        } finally {
            field.setInt(service, window);
        }
    }

    @Test
    void refundActivityIsImmutablePrivateAndScoped() throws Exception {
        var draft = add(create(UUID.randomUUID())).order();
        UUID id = draft.orderId();
        var paid = lifecycleResult(lifecycleHttp(id, "pay", draft.version(), "paid",
                new PaymentInput("CASH", draft.finalPayable(), null), scope)).order();
        var manager = role(OrderScope.Role.MANAGER);
        var owner = role(OrderScope.Role.OWNER);
        var other = new OrderScope(tenant, UUID.randomUUID(), UUID.randomUUID(), OrderScope.Role.OWNER);
        lifecycleResult(lifecycleHttp(id, "refund", paid.version(), "refund", Map.of("reason", "secret text"), manager));
        var report = new OrderActivity(transactions);
        assertScopedReport("owner-activity", owner);
        var page = as(owner, () -> report.list(manager.userId(), OrderActivity.Action.REFUND, null, null, 0));
        assertThat(page.entries()).hasSize(1);
        assertThat(page.entries().getFirst().amount()).isEqualByComparingTo(paid.paidTotal());
        assertThat(page.toString()).doesNotContain("secret text");
        assertThat(as(other, () -> report.list(null, null, null, null, 0)).entries()).isEmpty();
        assertThat(as(owner, () -> report.list(null, OrderActivity.Action.ITEM_APPROVAL, null, null, 0)).entries()).isEmpty();
        assertThatThrownBy(() -> as(manager, () -> report.list(null, null, null, null, 0)))
                .hasMessage("OWNER_REQUIRED");
        assertThatThrownBy(() -> root.update("DELETE FROM " + schema + ".order_refunds WHERE order_id=?", id))
                .hasMessageContaining("Order activity is immutable");
    }

    @Test
    void foreignManagerCannotCancelReleaseOrRefundAnotherStoresOrder() throws Exception {
        var sent = send(add(create(UUID.randomUUID())));
        var order = sent.order();
        var line = order.items().getFirst().orderItemId();
        var paid = settledQrOrder("isolated-credit").order();
        var date = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        String report = "sales-report?from=" + date + "&to=" + date;
        var sales = orderHttp(report, 0, "sales", null, role(OrderScope.Role.OWNER), "GET");
        assertThat(sales.statusCode()).isEqualTo(200);
        assertThat(json.readTree(sales.body()).at("/data/rows").size()).isPositive();
        var outsiderOwner = new OrderScope(UUID.randomUUID(), branch, actor, OrderScope.Role.OWNER);
        var hidden = orderHttp(report, 0, "sales", null, outsiderOwner, "GET");
        assertThat(hidden.statusCode()).isEqualTo(200);
        assertThat(json.readTree(hidden.body()).at("/data/rows").size()).isZero();
        assertThat(hidden.body()).doesNotContain(tenant.toString(), "isolated-credit");
        var operations = count("order_operations");
        var events = count("order_outbox");
        for (var outsider : List.of(
                new OrderScope(UUID.randomUUID(), branch, UUID.randomUUID(), OrderScope.Role.MANAGER),
                new OrderScope(tenant, UUID.randomUUID(), UUID.randomUUID(), OrderScope.Role.MANAGER))) {
            String itemPath = "items/" + line;
            var split = new SplitOrderInput(UUID.randomUUID(), List.of(line), UUID.randomUUID());
            record Attempt(String method, String path, Object input) {}

            for (var attempt : List.of(
                    new Attempt("GET", "", null),
                    new Attempt("GET", "operations/" + sent.operationId(), null),
                    new Attempt("GET", itemPath + "/preparation", null),
                    new Attempt("GET", "equal-bills", null),
                    new Attempt("GET", "contact", null),
                    new Attempt("GET", "contact/window", null),
                    new Attempt("GET", "demo-discounts", null),
                    new Attempt("POST", "demo-discounts", Map.of("lineDiscounts", List.of())),
                    new Attempt("POST", "discount-approval", Map.of("discount", Map.of("lineDiscounts", List.of()),
                            "approverId", UUID.randomUUID(), "pin", "1234")),
                    new Attempt("GET", "discount-approvers", null),
                    new Attempt("GET", "print/receipt", null),
                    new Attempt("GET", "print/pre-bill", null),
                    new Attempt("POST", "print/receipt", null),
                    new Attempt("POST", "print/pre-bill", null),
                    new Attempt("POST", "vietqr", null),
                    new Attempt("PUT", "contact", Map.of("name", "QA")),
                    new Attempt("PUT", itemPath, item()),
                    new Attempt("DELETE", itemPath, null),
                    new Attempt("DELETE", "contact", null),
                    new Attempt("POST", "discard", null),
                    new Attempt("POST", "items", item()),
                    new Attempt("POST", "send-to-kitchen", new Send(List.of(line))),
                    new Attempt("POST", "move-table", Map.of("targetTableId", UUID.randomUUID())),
                    new Attempt("POST", "split", split),
                    new Attempt("POST", "move-items", split),
                    new Attempt("POST", "merge", new MergeOrderInput(paid.orderId())),
                    new Attempt("POST", "pay", new PaymentInput("CASH", order.finalPayable(), null)),
                    new Attempt("POST", "equal-bills", Map.of("people", 2, "total", order.finalPayable())))) {
                var response = lifecycleHttp(order.orderId(), attempt.path(), order.version(),
                        UUID.randomUUID().toString(), attempt.input(), outsider, attempt.method());
                assertThat(response.statusCode()).as("%s %s", attempt.method(), attempt.path()).isIn(403, 404);
                assertThat(response.body()).doesNotContain("isolated-credit", "ít đá", order.orderId().toString());
            }
            var cancel = lifecycleHttp(order.orderId(), "items/" + line + "/cancel", order.version(),
                    "foreign-cancel", Map.of("reason", "INPUT_ERROR"), outsider);
            var release = lifecycleHttp(order.orderId(), "release-table", order.version(),
                    "foreign-release", Map.of(), outsider);
            var refund = lifecycleHttp(paid.orderId(), "refund", paid.version(), "foreign-refund",
                    Map.of("reason", "Refund", "manualQrRefundReference", "foreign-reference"), outsider);
            for (var result : List.of(cancel, release, refund)) {
                assertThat(result.statusCode()).as(result.body()).isEqualTo(404);
                assertThat(result.body()).contains("RESOURCE_NOT_FOUND").doesNotContain("isolated-credit");
            }
        }
        assertThat(count("order_operations")).isEqualTo(operations);
        assertThat(count("order_outbox")).isEqualTo(events);
        assertThat(as(scope, () -> service.get(order.orderId()).version())).isEqualTo(order.version());
        assertThat(as(scope, () -> service.get(paid.orderId()).version())).isEqualTo(paid.version());
        assertThat(count("order_refunds")).isZero();
    }

    @Test
    void mixedItemRefundUsesRemainingCashBeforeQrAndDoesNotDuplicateLines() throws Exception {
        var draft = add(add(create(UUID.randomUUID()))).order();
        UUID id = draft.orderId();
        var cash = lifecycleResult(lifecycleHttp(id, "pay", draft.version(), "cash",
                new PaymentInput("CASH", BigDecimal.ONE, null), scope));
        var bank = new PaymentInput("VIETQR", cash.order().balanceDue(), "bank-mixed-items");
        var paid = as(scope, () -> service.applyBankTransfer(id, cash.order().version(), "bank", bank));
        var manager = new OrderScope(tenant, branch, UUID.randomUUID(), OrderScope.Role.MANAGER);
        var line = paid.order().totals().groups().getFirst().lines().getFirst();
        var ids = List.of(line.orderItemId());
        int version = paid.order().version();
        assertThat(lifecycleHttp(id, "refund", version, "missing",
                Map.of("reason", "Dish", "orderItemIds", ids), manager).statusCode()).isEqualTo(400);
        assertThat(count("order_refunds")).isZero();
        var request = Map.of("reason", "Dish", "orderItemIds", ids, "manualQrRefundReference", "bank-part");
        var partial = lifecycleResult(lifecycleHttp(id, "refund", version, "first", request, manager));
        assertThat(lifecycleResult(lifecycleHttp(id, "refund", version, "first", request, manager))).isEqualTo(partial);
        assertThat(count("order_refunds")).isEqualTo(2);
        assertThat(root.queryForObject("SELECT amount FROM " + schema
                + ".order_refunds WHERE manual_qr_refund_reference='bank-part'", BigDecimal.class))
                .isEqualByComparingTo(line.gross().subtract(BigDecimal.ONE));
        var full = lifecycleResult(lifecycleHttp(id, "refund", partial.order().version(), "last",
                Map.of("reason", "Balance", "manualQrRefundReference", "bank-rest"), manager));
        assertThat(full.order().status()).isEqualTo(Order.Status.REFUNDED);
        assertThat(count("order_refunds")).isEqualTo(3);
        assertThat(root.queryForObject("SELECT sum(amount) FROM " + schema + ".order_refunds", BigDecimal.class))
                .isEqualByComparingTo(draft.finalPayable());
        assertThat(root.queryForObject("SELECT sum(cardinality(order_item_ids)) FROM " + schema
                + ".order_refunds", Integer.class)).isEqualTo(1);
    }

    @Test
    void onlyRefundedKdsLineGetsASeparateWasteReferenceAfterSaleReceipt() throws Exception {
        var draft = add(add(create(UUID.randomUUID()))).order();
        UUID id = draft.orderId();
        var paid = lifecycleResult(lifecycleHttp(id, "pay", draft.version(), "paid",
                new PaymentInput("CASH", draft.finalPayable(), null), scope)).order();
        var manager = new OrderScope(tenant, branch, UUID.randomUUID(), OrderScope.Role.MANAGER);
        var line = paid.totals().groups().getFirst().lines().getFirst().orderItemId();
        for (var item : paid.items()) {
            root.update("INSERT INTO " + schema + ".order_outbox(event_id,tenant_id,branch_id,order_id,"
                    + "target,payload,actor_id,actor_role,created_at,acknowledged_at) VALUES(?,?,?,?,'INVENTORY',"
                    + "jsonb_build_object('action','CHECK_PART','trigger','DONE','sourcePartId',?::uuid,"
                    + "'orderItemId',?::uuid),?,'CASHIER',now(),now())",
                    UUID.randomUUID(), tenant, branch, id, UUID.randomUUID(), item.orderItemId(), actor);
        }
        var request = Map.of("reason", "Wrong item", "orderItemIds", List.of(line));
        var refund = lifecycleResult(lifecycleHttp(id, "refund", paid.version(), "line-ref", request, manager));
        assertThat(lifecycleResult(lifecycleHttp(id, "refund", paid.version(), "line-ref", request, manager)))
                .isEqualTo(refund);
        assertThat(root.queryForList("SELECT payload->>'orderItemId' FROM " + schema
                + ".order_outbox WHERE order_id=? AND payload->>'action'='REFUND_WASTE'"
                + " AND operation_id IS NULL", String.class, id)).containsExactly(line.toString());
    }

    @Test
    void cashRefundByItemPreservesSnapshotAndRefundsOnlyRemainingCash() throws Exception {
        var draft = add(add(create(UUID.randomUUID()))).order();
        UUID id = draft.orderId();
        var paid = lifecycleResult(lifecycleHttp(id, "pay", draft.version(), "paid",
                new PaymentInput("CASH", draft.finalPayable(), null), scope)).order();
        var manager = new OrderScope(tenant, branch, UUID.randomUUID(), OrderScope.Role.MANAGER);
        var line = paid.totals().groups().getFirst().lines().getFirst();
        var request = Map.of("reason", "Wrong item", "orderItemIds", List.of(line.orderItemId()));
        var partial = lifecycleResult(lifecycleHttp(id, "refund", paid.version(), "first-line", request, manager));
        assertThat(partial.order().status()).isEqualTo(Order.Status.PARTIALLY_REFUNDED);
        assertThat(partial.order().refundedItemIds()).containsExactly(line.orderItemId());
        assertThat(lifecycleResult(lifecycleHttp(id, "refund", paid.version(), "first-line", request, manager)))
                .isEqualTo(partial);
        var version = partial.order().version();
        assertThat(lifecycleHttp(id, "refund", version, "again", request, manager).statusCode()).isEqualTo(409);
        assertThat(lifecycleHttp(id, "refund", version, "unknown",
                Map.of("reason", "Invalid", "orderItemIds", List.of(UUID.randomUUID())), manager).statusCode())
                .isEqualTo(409);
        assertThat(root.queryForObject("SELECT amount FROM " + schema + ".order_refunds WHERE order_id=?",
                BigDecimal.class, id)).isEqualByComparingTo(line.gross());
        var rest = lifecycleResult(lifecycleHttp(id, "refund", version, "rest",
                Map.of("reason", "Return remainder"), manager));
        assertThat(rest.order().status()).isEqualTo(Order.Status.REFUNDED);
        assertThat(rest.order().totals()).isEqualTo(paid.totals());
        assertThat(count("order_refunds")).isEqualTo(2);
        assertThat(root.queryForObject("SELECT sum(amount) FROM " + schema + ".order_refunds WHERE order_id=?",
                BigDecimal.class, id)).isEqualByComparingTo(paid.paidTotal());
    }

    @Test
    void cashRefundAndReplayRecordCashflowWithoutReturningIngredients() throws Exception {
        var draft = add(create(UUID.randomUUID())).order();
        UUID id = draft.orderId();
        var paid = lifecycleResult(lifecycleHttp(id, "pay", draft.version(), "cash-for-refund",
                new PaymentInput("CASH", draft.finalPayable(), null), scope)).order();
        assertThat(paid.status()).isEqualTo(Order.Status.PAID);
        var manager = new OrderScope(tenant, branch, UUID.randomUUID(), OrderScope.Role.MANAGER);
        var request = Map.of("reason", "Customer refund");

        var refunded = lifecycleResult(lifecycleHttp(id, "refund", paid.version(), "cash-refund", request, manager));
        assertThat(refunded.order().status()).isEqualTo(Order.Status.REFUNDED);
        String legacyPayload = "REFUND:" + id + "\n{\"reason\":\"Customer refund\"}";
        String legacyHash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(legacyPayload.getBytes(StandardCharsets.UTF_8)));
        assertThat(root.queryForObject("SELECT request_hash FROM " + schema
                + ".order_operations WHERE order_id=? AND idempotency_key='cash-refund'",
                String.class, id)).isEqualTo(legacyHash);
        assertThat(lifecycleResult(lifecycleHttp(id, "refund", paid.version(), "cash-refund", request, manager)))
                .isEqualTo(refunded);
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                + ".order_refunds WHERE order_id=?", Integer.class, id)).isOne();
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                + ".order_outbox WHERE order_id=? AND target='CASHFLOW' AND payload->>'action'='ORDER_REFUND'",
                Integer.class, id)).isOne();
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                + ".order_outbox WHERE order_id=? AND target='INVENTORY'", Integer.class, id)).isZero();
    }

    @Test
    void paidTakeawayRefundRequiresManagerAndRecordsOneCashflowEvent() throws Exception {
        var draft = add(takeaway(shift)).order();
        UUID id = draft.orderId();
        var paid = lifecycleResult(lifecycleHttp(id, "pay", draft.version(), "takeaway-pay",
                new PaymentInput("CASH", draft.finalPayable(), null), scope)).order();
        var request = Map.of("reason", "Customer refund");
        assertThat(lifecycleHttp(id, "refund", paid.version(), "cashier-refund", request, scope)
                .statusCode()).isEqualTo(403);
        var manager = new OrderScope(tenant, branch, UUID.randomUUID(), OrderScope.Role.MANAGER);
        var refund = lifecycleResult(lifecycleHttp(id, "refund", paid.version(), "takeaway-refund", request, manager));
        assertThat(refund.order().status()).isEqualTo(Order.Status.REFUNDED);
        assertThat(as(manager, () -> service.operation(id, refund.operationId())).deliveries())
                .singleElement()
                .satisfies(delivery -> assertThat(delivery.target()).isEqualTo("CASHFLOW"));
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                + ".order_refunds WHERE order_id=?", Integer.class, id)).isOne();
    }

    @Test
    void qrItemsRequireDistinctTransferReferencesAndPreserveTheBalance() throws Exception {
        var draft = add(add(create(UUID.randomUUID()))).order();
        UUID id = draft.orderId();
        var paid = as(scope, () -> service.applyBankTransfer(id, draft.version(), "payment",
                new PaymentInput("VIETQR", draft.finalPayable(), "original-qr"))).order();
        var manager = new OrderScope(tenant, branch, UUID.randomUUID(), OrderScope.Role.MANAGER);
        var items = List.of(paid.items().getFirst().orderItemId());
        var first = Map.of("reason", "Dish", "orderItemIds", items, "manualQrRefundReference", "bank-line");
        assertThat(lifecycleHttp(id, "refund", paid.version(), "missing",
                Map.of("reason", "Dish", "orderItemIds", items), manager).statusCode()).isEqualTo(400);
        var result = lifecycleResult(lifecycleHttp(id, "refund", paid.version(), "first", first, manager));
        assertThat(result.order().status()).isEqualTo(Order.Status.PARTIALLY_REFUNDED);
        int version = result.order().version();
        var duplicate = lifecycleHttp(id, "refund", version, "duplicate",
                Map.of("reason", "Rest", "manualQrRefundReference", "bank-line"), manager);
        assertThat(duplicate.statusCode()).isEqualTo(409);
        assertThat(duplicate.body()).contains("MANUAL_QR_REFUND_REFERENCE_ALREADY_USED");
        assertThat(count("order_refunds")).isOne();
        var rest = lifecycleResult(lifecycleHttp(id, "refund", version, "rest",
                Map.of("reason", "Rest", "manualQrRefundReference", "bank-rest"), manager));
        assertThat(rest.order().status()).isEqualTo(Order.Status.REFUNDED);
        assertThat(root.queryForObject("SELECT sum(amount) FROM " + schema
                + ".order_refunds WHERE order_id=? AND payment_method='VIETQR'", BigDecimal.class, id))
                .isEqualByComparingTo(paid.paidTotal());
    }

    @Test
    void manualQrRefundRecordsOneReferenceAndPreservesOriginalPayment() throws Exception {
        var first = settledQrOrder("incoming-qr-1");
        var id = first.order().orderId();
        var manager = new OrderScope(tenant, branch, UUID.randomUUID(), OrderScope.Role.MANAGER);
        var foreign = new OrderScope(tenant, UUID.randomUUID(), UUID.randomUUID(), OrderScope.Role.MANAGER);
        var absent = Map.of("reason", "Refund");
        var reference = Map.of("reason", "Refund", "manualQrRefundReference", "  external-refund-1  ");
        assertThat(lifecycleHttp(id, "refund", first.order().version(), "bad-role", reference, scope)
                .statusCode()).isEqualTo(403);
        assertThat(lifecycleHttp(id, "refund", first.order().version(), "bad-branch", reference, foreign)
                .statusCode()).isEqualTo(404);
        var missing = lifecycleHttp(id, "refund", first.order().version(), "missing", absent, manager);
        assertThat(missing.statusCode()).isEqualTo(400);
        assertThat(missing.body()).contains("MANUAL_QR_REFUND_REFERENCE_REQUIRED");
        var incoming = lifecycleHttp(id, "refund", first.order().version(), "incoming",
                Map.of("reason", "Refund", "manualQrRefundReference", "incoming-qr-1"), manager);
        assertThat(incoming.statusCode()).isEqualTo(400);
        assertThat(incoming.body()).contains("MANUAL_QR_REFUND_REFERENCE_INVALID");
        var tooLong = lifecycleHttp(id, "refund", first.order().version(), "too-long",
                Map.of("reason", "Refund", "manualQrRefundReference", "x".repeat(129)), manager);
        assertThat(tooLong.statusCode()).isEqualTo(400);
        assertThat(count("order_refunds")).isZero();

        var refunded = lifecycleResult(lifecycleHttp(id, "refund", first.order().version(),
                "qr-refund", reference, manager));
        assertThat(refunded.order().status()).isEqualTo(Order.Status.REFUNDED);
        assertThat(lifecycleResult(lifecycleHttp(id, "refund", first.order().version(),
                "qr-refund", reference, manager))).isEqualTo(refunded);
        assertThat(lifecycleHttp(id, "refund", first.order().version(), "qr-refund",
                Map.of("reason", "Refund", "manualQrRefundReference", "changed-refund"), manager)
                .statusCode()).isEqualTo(409);
        assertThat(root.queryForObject("SELECT manual_qr_refund_reference FROM " + schema
                + ".order_refunds WHERE order_id=? AND payment_method='VIETQR'",
                String.class, id)).isEqualTo("external-refund-1");
        assertThat(root.queryForObject("SELECT transaction_reference FROM " + schema
                + ".order_payments WHERE order_id=?", String.class, id)).isEqualTo("incoming-qr-1");
        assertThat(root.queryForObject("SELECT payload->>'manualQrRefundReference' FROM " + schema
                + ".order_outbox WHERE order_id=? AND target='CASHFLOW' AND payload->>'action'='ORDER_REFUND'",
                String.class, id)).isEqualTo("external-refund-1");
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                + ".order_outbox WHERE order_id=? AND target='INVENTORY'", Integer.class, id)).isZero();

        var second = settledQrOrder("incoming-qr-2");
        var duplicate = lifecycleHttp(second.order().orderId(), "refund", second.order().version(),
                "duplicate-qr-refund", reference, manager);
        assertThat(duplicate.statusCode()).isEqualTo(409);
        assertThat(duplicate.body()).contains("MANUAL_QR_REFUND_REFERENCE_ALREADY_USED");
        assertThat(root.queryForObject("SELECT status FROM " + schema + ".orders WHERE order_id=?",
                String.class, second.order().orderId())).isEqualTo("PAID");
        assertThat(count("order_refunds")).isOne();
    }

    private Result settledQrOrder(String incomingReference) {
        var draft = add(create(UUID.randomUUID())).order();
        return as(scope, () -> service.applyBankTransfer(draft.orderId(), draft.version(),
                UUID.randomUUID().toString(), new PaymentInput("VIETQR", draft.finalPayable(), incomingReference)));
    }

    @Test
    void changedTotalInvalidatesPreviewAndQrSettlesOnlyTheLastBill() throws Exception {
        var original = add(create(UUID.randomUUID()));
        var id = original.order().orderId();
        var direct = new PaymentInput("VIETQR", original.order().balanceDue(), "direct");
        assertThat(lifecycleHttp(id, "pay", original.order().version(), "no-session", direct, scope)
                .statusCode()).isEqualTo(400);
        assertThatThrownBy(() -> as(scope, () -> service.pay(id, original.order().version(), "no-session", direct)))
                .hasMessage("VIETQR_SESSION_REQUIRED");
        assertThat(count("order_payments")).isZero();
        var confirmed = lifecycleResult(lifecycleHttp(id, "equal-bills", original.order().version(),
                "preview", Map.of("people", 2, "total", original.order().finalPayable()), scope));
        var updated = add(confirmed);
        assertThat(as(scope, () -> service.bills(id)).people()).isZero();
        var split = lifecycleResult(lifecycleHttp(id, "equal-bills", updated.order().version(),
                "new-preview", Map.of("people", 2, "total", updated.order().finalPayable()), scope));
        var total = updated.order().finalPayable();
        var first = new EqualBills(total, 2).amount(1);
        var part = lifecycleResult(lifecycleHttp(id, "pay", split.order().version(), "first",
                new PaymentInput("CASH", first, null, null, 1), scope));
        var bank = new PaymentInput("VIETQR", part.order().balanceDue(), "bank-2");
        assertThat(lifecycleHttp(id, "pay", part.order().version(), "direct-qr", bank, scope)
                .statusCode()).isEqualTo(400);
        var paid = as(scope, () -> service.applyBankTransfer(id, part.order().version(), "bank", bank));
        assertThat(paid.order().status()).isEqualTo(Order.Status.PAID);
        assertThat(as(scope, () -> service.bills(id)).paid().get(2)).isEqualByComparingTo(total.subtract(first));
        var manager = new OrderScope(tenant, branch, UUID.randomUUID(), OrderScope.Role.MANAGER);
        var invalid = lifecycleHttp(id, "refund", paid.order().version(), "original-credit",
                Map.of("reason", "Refund", "manualQrRefundReference", "bank-2"), manager);
        assertThat(invalid.statusCode()).isEqualTo(400);
        assertThat(invalid.body()).contains("MANUAL_QR_REFUND_REFERENCE_INVALID");
        assertThat(count("order_refunds")).isZero();
        var mixedRefund = lifecycleHttp(id, "refund", paid.order().version(), "mixed-refund",
                Map.of("reason", "Refund", "manualQrRefundReference", "external-mixed"), manager);
        assertThat(mixedRefund.statusCode()).as(mixedRefund.body()).isEqualTo(200);
        assertThat(count("order_refunds")).isEqualTo(2);
        assertThat(root.queryForObject("SELECT amount FROM " + schema
                + ".order_refunds WHERE order_id=? AND payment_method='CASH' AND manual_qr_refund_reference IS NULL",
                BigDecimal.class, id)).isEqualByComparingTo(first);
        assertThat(root.queryForObject("SELECT amount FROM " + schema
                + ".order_refunds WHERE order_id=? AND payment_method='VIETQR'"
                + " AND manual_qr_refund_reference='external-mixed'", BigDecimal.class, id))
                .isEqualByComparingTo(total.subtract(first));
    }

    @Test
    void mixedExternalPaymentsRequireReferencesWithoutPartialEffects() throws Exception {
        var ready = add(create(UUID.randomUUID()));
        var id = ready.order().orderId();
        int version = ready.order().version();
        int payments = count("order_payments");
        int events = count("order_outbox");
        for (var method : List.of("CARD", "OTHER")) {
            for (String reference : new String[] {null, "  ", "x".repeat(129)}) {
                var rejected = lifecycleHttp(id, "pay", version, UUID.randomUUID().toString(),
                        new PaymentInput(method, BigDecimal.ONE, reference), scope);
                assertThat(rejected.statusCode()).as(rejected.body()).isEqualTo(400);
                assertThat(rejected.body()).contains("INVALID_TRANSACTION_REFERENCE");
            }
        }
        assertThat(count("order_payments")).isEqualTo(payments);
        assertThat(count("order_outbox")).isEqualTo(events);
        var card = new PaymentInput("CARD", BigDecimal.ONE, "terminal-01");
        var partial = lifecycleResult(lifecycleHttp(id, "pay", version, "first-card", card, scope));
        assertThat(partial.order().status()).isNotEqualTo(Order.Status.PAID);
        var wallet = new PaymentInput("OTHER", partial.order().balanceDue(), "wallet-01");
        int next = partial.order().version();
        var finalOrder = lifecycleResult(lifecycleHttp(id, "pay", next, "wallet", wallet, scope));
        assertThat(finalOrder.order().status()).isEqualTo(Order.Status.PAID);
        assertThat(finalOrder.order().balanceDue()).isZero();
        lifecycleResult(lifecycleHttp(id, "pay", next, "wallet", wallet, scope));
        assertThat(count("order_payments")).isEqualTo(payments + 2);
        assertThat(root.queryForList("SELECT transaction_reference FROM " + schema
                + ".order_payments WHERE order_id=?", String.class, id))
                .containsExactlyInAnyOrder("terminal-01", "wallet-01");
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                + ".order_outbox WHERE order_id=? AND target='CASHFLOW'", Integer.class, id))
                .isEqualTo(2);
    }

    @Test
    void paymentPreservesOffsetQuoteAndRecordsOneReceipt() throws Exception {
        verifyOffsetPayment(false);
        verifyOffsetPayment(true);
    }

    private void verifyOffsetPayment(boolean served) throws Exception {
        var draft = add(create(UUID.randomUUID()));
        var order = draft.order();
        var id = order.orderId();
        String items = schema + ".order_items";
        as(scope, () -> transactions.write(sql -> sql.update(
                "UPDATE order_items SET quote=jsonb_set(quote,'{verifiedAt}',to_jsonb(?::text))"
                + " WHERE order_id=?", "2026-11-16T07:00:00+07:00", id)));
        String snapshot = "SELECT quote::text FROM " + items + " WHERE order_id=?";
        var before = root.queryForObject(snapshot, String.class, id);
        assertThat(before).contains("07:00:00+07:00");
        int version = order.version();
        if (served) {
            var sent = send(draft);
            var serving = as(scope, () -> repository.get(id));
            var item = serving.order().items().getFirst().orderItemId();
            serving.order().progress(item, Order.Progress.IN_PROGRESS);
            serving.order().progress(item, Order.Progress.DONE);
            serving.order().progress(item, Order.Progress.SERVED);
            version = as(scope, () -> repository.save(serving, sent.order().version())).version();
        }
        var input = new PaymentInput("CASH", order.balanceDue(), null);
        for (int i = 0; i < 2; i++) {
            var result = lifecycleResult(lifecycleHttp(id, "pay", version, "offset-pay-" + served, input, scope));
            assertThat(result.order().balanceDue()).isZero();
        }
        assertThat(root.queryForObject(snapshot, String.class, id)).isEqualTo(before);
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                + ".order_payments WHERE order_id=?", Integer.class, id)).isOne();
    }

    @Test
    void draftPublishesCurrentAmountToTable() throws Exception {
        var order = add(create(UUID.randomUUID())).order();
        assertThat(order.balanceDue()).isPositive();
        var changed = as(scope, () -> service.replace(order.orderId(), order.items().getFirst().orderItemId(),
                order.version(), "change-quantity", new ItemInput(variant, 3, List.of(), "ít đá"))).order();
        assertThat(changed.balanceDue()).isGreaterThan(order.balanceDue());
        assertTableAmount(order.orderId(), order.version(), order.balanceDue());
        assertTableAmount(changed.orderId(), changed.version(), changed.balanceDue());
    }

    private void assertTableAmount(UUID id, int version, BigDecimal expected) {
        assertThat(root.queryForObject("SELECT (payload->>'currentAmount')::numeric FROM " + schema
                + ".order_outbox WHERE target='TABLE' AND order_id=? AND (payload->>'orderVersion')::int=?",
                BigDecimal.class, id, version)).isEqualByComparingTo(expected);
    }

    @Test
    void paymentsPreserveReleasedAndTakeawayClaimsInPostgres() throws Exception {
        var ready = add(create(UUID.randomUUID()));
        var released = lifecycleResult(lifecycleHttp(ready.order().orderId(), "release-table",
                ready.order().version(), "release-before-pay", null, scope));
        long epoch = as(scope, () -> repository.get(ready.order().orderId()).claimEpoch());
        var partial = lifecycleResult(lifecycleHttp(ready.order().orderId(), "pay", released.order().version(),
                "released-partial", new PaymentInput("CASH", BigDecimal.ONE, null), scope));
        var paid = lifecycleResult(lifecycleHttp(ready.order().orderId(), "pay", partial.order().version(),
                "released-final", new PaymentInput("CARD", partial.order().balanceDue(), "terminal-01"), scope));
        assertThat(partial.order().holdsTable()).isFalse();
        assertThat(paid.order().holdsTable()).isFalse();
        assertThat(as(scope, () -> repository.get(ready.order().orderId()).claimEpoch())).isEqualTo(epoch);
        var takeaway = add(takeaway(shift));
        int epochs = count("order_table_epochs");
        var takeawayPaid = lifecycleResult(lifecycleHttp(takeaway.order().orderId(), "pay", takeaway.order().version(),
                "takeaway-paid", new PaymentInput("CASH", takeaway.order().balanceDue(), null), scope));
        assertThat(takeawayPaid.order().holdsTable()).isFalse();
        assertThat(takeawayPaid.order().tableId()).isNull();
        assertThat(count("order_table_epochs")).isEqualTo(epochs);
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                + ".order_outbox WHERE target='TABLE' AND order_id=?", Integer.class,
                takeaway.order().orderId())).isZero();

        var pending = add(takeaway(shift)).order();
        var id = pending.orderId();
        var version = pending.version();
        var manager = role(OrderScope.Role.MANAGER);
        var substitute = new PaymentInput("CASH", pending.balanceDue(), null, "Retired drawer");
        assertThat(lifecycleHttp(id, "pay", version, "active", substitute, manager).statusCode()).isEqualTo(400);
        owners.revokedCounter = owners.currentCounter = UUID.randomUUID();
        assertThat(lifecycleHttp(id, "pay", version, "same", substitute, manager).statusCode()).isEqualTo(403);
        owners.currentCounter = UUID.randomUUID();
        assertThat(lifecycleHttp(id, "pay", version, "cashier", substitute, scope).statusCode()).isEqualTo(403);
        assertThat(lifecycleHttp(id, "pay", version, "missing",
                new PaymentInput("CASH", pending.balanceDue(), null), manager).statusCode()).isEqualTo(403);
        assertThat(lifecycleHttp(id, "pay", version + 1, "stale", substitute, manager).statusCode()).isEqualTo(412);
        var collected = lifecycleResult(lifecycleHttp(id, "pay", version, "substitute", substitute, manager));
        assertThat(collected.order().shiftId()).isEqualTo(shift);
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                + ".order_payments WHERE order_id=? AND original_counter=? AND collecting_counter=?"
                + " AND paid_by=? AND substitute_reason='Retired drawer'", Integer.class,
                id, owners.revokedCounter, owners.currentCounter, manager.userId())).isOne();
    }

    @Test
    void deniedPaymentAndFullPaymentRollbackLeaveClaimEpochAndOutboxUntouched() throws Exception {
        var ready = add(create(UUID.randomUUID()));
        UUID id = ready.order().orderId();
        var payment = new PaymentInput("CASH", ready.order().balanceDue(), null);
        int outbox = count("order_outbox"), operations = count("order_operations");
        long epoch = as(scope, () -> repository.get(id).claimEpoch());
        for (var foreign : List.of(role(OrderScope.Role.WAITER),
                new OrderScope(UUID.randomUUID(), branch, actor, OrderScope.Role.CASHIER),
                new OrderScope(tenant, UUID.randomUUID(), actor, OrderScope.Role.CASHIER))) {
            assertThat(lifecycleHttp(id, "pay", ready.order().version(), "denied-claim", payment, foreign).statusCode())
                    .isIn(403, 404);
        }
        assertThatThrownBy(() -> as(scope, () -> transactions.write(sql -> {
            service.pay(id, ready.order().version(), "rollback-full-claim", payment);
            throw new IllegalStateException("forced full-payment rollback");
        }))).hasMessage("forced full-payment rollback");
        var current = as(scope, () -> repository.get(id));
        assertThat(current.order().holdsTable()).isTrue();
        assertThat(current.claimEpoch()).isEqualTo(epoch);
        assertThat(current.version()).isEqualTo(ready.order().version());
        assertThat(current.order().paidSnapshot()).isNull();
        assertThat(count("order_payments")).isZero();
        assertThat(count("order_outbox")).isEqualTo(outbox);
        assertThat(count("order_operations")).isEqualTo(operations);
    }

    @Test
    void concurrentPaymentReleaseAndCreateKeepOneHolderAndOnePayment() throws Exception {
        var table = UUID.randomUUID();
        var ready = add(create(table));
        UUID id = ready.order().orderId();
        var payment = new PaymentInput("CASH", ready.order().balanceDue(), null);
        var barrier = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(3)) {
            var pay = pool.submit(() -> {
                barrier.await();
                return lifecycleHttp(id, "pay", ready.order().version(), "race-pay", payment, scope);
            });
            var release = pool.submit(() -> {
                barrier.await();
                return lifecycleHttp(
                        id, "release-table", ready.order().version(), "race-release", null, scope);
            });
            var create = pool.submit(() -> {
                barrier.await();
                try {
                    create(table);
                    return 201;
                } catch (OrderFailure failure) {
                    assertThat(failure.code()).isEqualTo("ORDER_OR_TABLE_ALREADY_CLAIMED");
                    return 409;
                }
            });
            barrier.countDown();
            int payStatus = pay.get(15, TimeUnit.SECONDS).statusCode();
            int releaseStatus = release.get(15, TimeUnit.SECONDS).statusCode();
            int createStatus = create.get(15, TimeUnit.SECONDS);
            assertThat(List.of(payStatus, releaseStatus)).containsExactlyInAnyOrder(200, 412);
            assertThat(createStatus).isIn(201, 409);
            var current = as(scope, () -> repository.get(id));
            if (payStatus == 412) {
                var retried = lifecycleResult(lifecycleHttp(id, "pay", current.version(), "race-pay-retry", payment, scope));
                assertThat(retried.order().holdsTable()).isFalse();
            } else {
                assertThat(current.order().holdsTable()).isTrue();
                lifecycleResult(lifecycleHttp(id, "release-table", current.version(), "race-release-retry", null, scope));
            }
            if (createStatus == 409) {
                create(table);
            }
            assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                    + ".orders WHERE table_id=? AND holds_table", Integer.class, table)).isEqualTo(1);
            assertThat(count("order_payments")).isEqualTo(1);
            assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                    + ".order_outbox WHERE target='CASHFLOW'", Integer.class)).isEqualTo(1);
            assertThat(as(scope, () -> repository.get(id).order().holdsTable())).isFalse();
            System.out.println("AR50_RACE " + json.writeValueAsString(Map.of(
                    "payStatus", payStatus, "releaseStatus", releaseStatus, "createStatus", createStatus,
                    "finalActiveHolders", 1, "finalPayments", 1)));
        }
    }

    @Test
    void simultaneousFullPaymentRetriesCommitOneClaimPreservingResult() throws Exception {
        var ready = add(create(UUID.randomUUID()));
        UUID id = ready.order().orderId();
        var input = new PaymentInput("CASH", ready.order().balanceDue(), null);
        var barrier = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<HttpResponse<String>> operation = () -> {
                barrier.await();
                return lifecycleHttp(id, "pay", ready.order().version(), "same-full-payment", input, scope);
            };
            var first = pool.submit(operation);
            var second = pool.submit(operation);
            barrier.countDown();
            var a = first.get(15, TimeUnit.SECONDS);
            var b = second.get(15, TimeUnit.SECONDS);
            assertThat(lifecycleResult(a).order().holdsTable()).isTrue();
            assertThat(lifecycleResult(b)).isEqualTo(lifecycleResult(a));
        }
        assertThat(count("order_payments")).isEqualTo(1);
        assertThat(root.queryForObject("SELECT count(*) FROM " + schema
                + ".order_outbox WHERE target='CASHFLOW'", Integer.class)).isEqualTo(1);
        assertThat(lifecycleHttp(id, "pay", ready.order().version(), "same-full-payment",
                new PaymentInput("CASH", BigDecimal.ONE, null), scope).statusCode()).isEqualTo(409);
        assertThat(lifecycleHttp(id, "pay", ready.order().version(), "stale-new-payment", input, scope)
                .statusCode()).isEqualTo(412);
        assertThat(count("order_payments")).isEqualTo(1);
    }

    static Result lifecycleResult(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json.readValue(json.readTree(response.body()).path("data").toString(), Result.class);
    }

    static HttpResponse<String> lifecycleHttp(UUID id, String action, int version, String key,
                                               Object body, OrderScope identity) throws Exception {
        return lifecycleHttp(id, action, version, key, body, identity, "POST");
    }

    static HttpResponse<String> lifecycleHttp(UUID id, String action, int version, String key,
                                               Object body, OrderScope identity, String method) throws Exception {
        return orderHttp(id + (action.isEmpty() ? "" : "/" + action), version, key, body, identity, method);
    }

    static HttpResponse<String> orderHttp(String path, int version, String key, Object body,
                                          OrderScope identity, String method) throws Exception {
        int port = app.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/orders" + (path.isEmpty() ? "" : "/" + path)))
                .timeout(Duration.ofSeconds(10))
                .header("X-Internal-Secret", "qa-business-gateway")
                .header("X-Tenant-Id", identity.tenantId().toString())
                .header("X-Branch-Id", identity.branchId().toString())
                .header("X-User-Id", identity.userId().toString())
                .header("X-User-Role", identity.role().name())
                .header("If-Match", "\"" + version + "\"")
                .header("Idempotency-Key", key)
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .build();
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    static HikariDataSource admin;
    static JdbcTemplate root, jdbc;
    static String schema, role;
    static ConfigurableApplicationContext app;
    static OrderService service;
    static OrderRepository repository;
    static OrderTransactionExecutor transactions;
    static OwnerTestDouble owners;
    static JsonMapper json;
    static MockMvc mvc;
    static OrderContactService contacts;
    static final UUID tenant = UUID.randomUUID(),
            branch = UUID.randomUUID(),
            actor = UUID.randomUUID();
    static final UUID shift = UUID.randomUUID(),
            variant = UUID.randomUUID(),
            area = UUID.randomUUID();
    static final OrderScope scope = new OrderScope(tenant, branch, actor, OrderScope.Role.CASHIER);

    @TestConfiguration
    static class OwnerConfiguration {
        @Bean
        @Primary
        OwnerTestDouble testOwners() {
            return new OwnerTestDouble();
        }
    }

    static class OwnerTestDouble implements OrderDependencies {
        volatile boolean unavailable;
        volatile String revision = "v1";
        volatile int recipeVersion = 1;
        volatile BigDecimal unitPrice = new BigDecimal("108000");
        volatile String shiftStatus = "OPEN";
        volatile UUID revokedCounter, currentCounter, activeCounter;
        volatile List<SentItemChange.Fact> preparation = List.of();

        public List<SentItemChange.Fact> preparation(UUID itemId) {
            return preparation;
        }

        public UUID currentPos() {
            if (currentCounter == null) {
                return OrderDependencies.super.currentPos();
            }
            return currentCounter;
        }

        volatile boolean takeawayEnabled = true, contactPublished = false;
        volatile long queueStart = 1, queueLimit = 9999999999L;
        final AtomicInteger tableCalls = new AtomicInteger();
        final UUID recipe1 = UUID.randomUUID(), recipe2 = UUID.randomUUID();

        void available() {
            if (unavailable) {
                throw new OrderFailure(503, "DEPENDENCY_UNAVAILABLE");
            }
        }

        public Order.OpenShift verifyShift(UUID id) {
            available();
            var s = OrderScopeContext.require();
            if (revokedCounter != null) {
                return new Order.OpenShift(id, s.tenantId(), s.branchId(), shiftStatus, revokedCounter, "REVOKED");
            }
            if (activeCounter != null) {
                return new Order.OpenShift(id, s.tenantId(), s.branchId(), shiftStatus, activeCounter, "ACTIVE");
            }
            return new Order.OpenShift(id, s.tenantId(), s.branchId(), shiftStatus);
        }

        public String transferTableName(UUID id, boolean vacant) {
            verifyTable(id);
            return "Table " + id;
        }

        public void verifyTable(UUID id) {
            available();
            tableCalls.incrementAndGet();
        }

        public TakeawayPolicy takeawayPolicy() {
            available();
            var s = OrderScopeContext.require();
            return new TakeawayPolicy(
                    s.tenantId(),
                    s.branchId(),
                    takeawayEnabled,
                    "Asia/Ho_Chi_Minh",
                    LocalTime.of(4, 0),
                    queueStart,
                    queueLimit,
                    "policy-v1",
                    Instant.now().minusSeconds(60),
                    Instant.now().plusSeconds(3600),
                    contactPublished,
                    contactPublished ? 7 : null);
        }

        public Order.Quote quote(ItemInput input) {
            available();
            return new Order.Quote(
                    input.variantId(),
                    unitPrice,
                    new BigDecimal("8"),
                    area,
                    revision,
                    Instant.parse("2026-11-16T00:00:00Z"),
                    List.of());
        }

        public RecipeReferenceSet references(Order.Item item) {
            available();
            return new RecipeReferenceSet(
                    List.of(
                            new RecipeReferenceSet.Reference(
                                    recipeVersion == 1 ? recipe1 : recipe2,
                                    RecipeReferenceSet.OwnerType.PRODUCT_VARIANT,
                                    item.quote().variantId(),
                                    recipeVersion)));
        }

        public void deliver(String target, String payload) {
            available();
        }
    }

    @BeforeAll
    static void setup() {
        String url = System.getenv("ORDER_TEST_JDBC_URL"),
                user = System.getenv("ORDER_TEST_DB_USER"),
                password = System.getenv("ORDER_TEST_DB_PASSWORD");
        if (url == null
                || !url.matches(
                        "jdbc:postgresql://(127[.]0[.]0[.]1|localhost):[0-9]+/order_us19_test")
                || user == null
                || password == null) {
            throw new IllegalStateException("Isolated Order QA configuration required");
        }
        var config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(user);
        config.setPassword(password);
        config.setMaximumPoolSize(2);
        admin = new HikariDataSource(config);
        root = new JdbcTemplate(admin);
        String suffix = UUID.randomUUID().toString().replace("-", "");
        schema = "order_business_" + suffix;
        role = "order_business_" + suffix;
        String runtimePassword = UUID.randomUUID().toString().replace("-", "");
        root.execute("CREATE SCHEMA " + schema);
        try (var connection = admin.getConnection();
                var statement = connection.createStatement()) {
            statement.execute(
                    "CREATE ROLE "
                            + role
                            + " LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE NOINHERIT"
                            + " PASSWORD '"
                            + runtimePassword
                            + "'");
        } catch (SQLException ex) {
            throw new IllegalStateException("Cannot create isolated QA role");
        }
        Flyway.configure()
                .dataSource(admin)
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/migration")
                .load()
                .migrate();
        root.execute("GRANT USAGE ON SCHEMA " + schema + " TO " + role);
        root.execute(
                "GRANT SELECT,INSERT,UPDATE ON "
                        + schema
                        + ".orders,"
                        + schema
                        + ".reservation_windows,"
                        + schema
                        + ".table_reservations,"
                        + schema
                        + ".order_table_epochs,"
                        + schema
                        + ".order_outbox TO "
                        + role);
        root.execute("GRANT SELECT,INSERT,UPDATE,DELETE ON " + schema + ".order_items TO " + role);
        root.execute(
                "GRANT SELECT,INSERT ON "
                        + schema
                        + ".order_send_batches,"
                        + schema
                        + ".order_send_parts,"
                        + schema
                        + ".order_operations TO "
                        + role);
        root.execute(
                "GRANT SELECT,INSERT,UPDATE ON " + schema + ".order_queue_counters TO " + role);
        root.execute(
                "GRANT SELECT,INSERT,UPDATE,DELETE ON " + schema + ".order_contacts TO " + role);
        root.execute("GRANT SELECT,INSERT ON " + schema + ".order_contact_audit TO " + role);
        root.execute("GRANT SELECT,INSERT ON " + schema + ".order_shift_seals TO " + role);
        root.execute("GRANT SELECT,INSERT ON " + schema + ".order_discount_approval_uses TO " + role);
        root.execute("GRANT SELECT,INSERT ON " + schema + ".order_refund_approval_uses TO " + role);
        root.execute("GRANT SELECT,INSERT ON " + schema + ".order_item_approvals,"
                + schema + ".order_item_approval_uses TO " + role);
        root.execute("GRANT SELECT,INSERT ON " + schema + ".order_refunds TO " + role);
        root.execute("GRANT SELECT ON " + schema + ".order_vietqr_transfers,"
                + schema + ".order_vietqr_sessions,"
                + schema + ".order_vietqr_requests TO " + role);
        root.execute(
                "GRANT SELECT,INSERT,UPDATE,DELETE ON "
                        + schema
                        + ".order_discounts,"
                        + schema
                        + ".order_line_discounts,"
                        + schema
                        + ".order_service_fees,"
                        + schema
                        + ".order_payments TO "
                        + role);
        app =
                new SpringApplicationBuilder(
                                OrderServiceApplication.class, OwnerConfiguration.class)
                        .run(
                                "--server.port=0",
                                "--spring.datasource.url=" + url + "?currentSchema=" + schema,
                                "--spring.datasource.username=" + role,
                                "--spring.datasource.password=" + runtimePassword,
                                "--spring.flyway.enabled=false",
                                "--order.gateway-secret=qa-business-gateway",
                                "--order.dependencies.cashflow.secret=qa-shift-pair",
                                "--order.outbox.authorities=",
                                "--order.job-scopes=" + tenant + ":" + branch,
                                "--order.contact-cleanup.authorities="
                                        + tenant
                                        + ":"
                                        + branch
                                        + ":"
                                        + actor
                                        + ":CASHIER",
                                "--order.contact-cleanup.poll-ms=3600000",
                                "--logging.level.root=WARN");
        jdbc = app.getBean(JdbcTemplate.class);
        service = app.getBean(OrderService.class);
        repository = app.getBean(OrderRepository.class);
        transactions = app.getBean(OrderTransactionExecutor.class);
        owners = app.getBean(OwnerTestDouble.class);
        json = app.getBean(JsonMapper.class);
        contacts = app.getBean(OrderContactService.class);
        mvc =
                MockMvcBuilders.webAppContextSetup((WebApplicationContext) app)
                        .apply(springSecurity())
                        .build();
    }

    @BeforeEach
    void reset() {
        root.execute(
                "TRUNCATE "
                        + schema
                        + ".order_item_approval_uses,"
                        + schema
                        + ".order_item_approvals,"
                        + schema
                        + ".order_outbox,"
                        + schema
                        + ".order_operations,"
                        + schema
                        + ".order_send_parts,"
                        + schema
                        + ".order_send_batches,"
                        + schema
                        + ".order_line_discounts,"
                        + schema
                        + ".order_discounts,"
                        + schema
                        + ".order_service_fees,"
                        + schema
                        + ".order_payments,"
                        + schema
                        + ".order_shift_seals,"
                        + schema
                        + ".order_refunds,"
                        + schema
                        + ".order_vietqr_requests,"
                        + schema
                        + ".order_vietqr_transfers,"
                        + schema
                        + ".order_vietqr_sessions,"
                        + schema
                        + ".order_items,"
                        + schema
                        + ".orders,"
                        + schema
                        + ".reservation_windows,"
                        + schema
                        + ".table_reservations,"
                        + schema
                        + ".order_table_epochs,"
                        + schema
                        + ".order_queue_counters,"
                        + schema
                        + ".order_contacts,"
                        + schema
                        + ".order_contact_audit");
        owners.unavailable = false;
        owners.revision = "v1";
        owners.recipeVersion = 1;
        owners.unitPrice = new BigDecimal("108000");
        owners.shiftStatus = "OPEN";
        owners.revokedCounter = owners.currentCounter = owners.activeCounter = null;
        owners.preparation = List.of();
        OrderScopeContext.clear();
        owners.takeawayEnabled = true;
        owners.contactPublished = false;
        owners.queueStart = 1;
        owners.queueLimit = 9999999999L;
        owners.tableCalls.set(0);
    }

    @AfterEach
    void clear() {
        OrderScopeContext.clear();
    }

    @AfterAll
    static void cleanup() {
        if (app != null) {
            app.close();
        }
        if (root != null && schema != null) {
            root.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            root.execute("DROP ROLE IF EXISTS " + role);
        }
        if (admin != null) {
            admin.close();
        }
    }

    static <T> T as(OrderScope s, Supplier<T> work) {
        return OrderScopeContext.call(s, work);
    }

    static Result create(UUID table) {
        return as(
                scope,
                () ->
                        service.create(
                                UUID.randomUUID().toString(),
                                new Create(UUID.randomUUID(), shift, table, Order.Source.POS)));
    }

    static ItemInput item() {
        return new ItemInput(variant, 2, List.of(), "ít đá");
    }

    static Result add(Result order) {
        return as(
                scope,
                () ->
                        service.add(
                                order.order().orderId(),
                                order.order().version(),
                                UUID.randomUUID().toString(),
                                item()));
    }

    static Result send(Result order) {
        return as(
                scope,
                () ->
                        service.send(
                                order.order().orderId(),
                                order.order().version(),
                                UUID.randomUUID().toString(),
                                new Send(
                                        order.order().items().stream()
                                                .filter(i -> i.status() == Order.Progress.DRAFT)
                                                .map(Order.Item::orderItemId)
                                                .toList())));
    }

    int count(String table) {
        return root.queryForObject("SELECT count(*) FROM " + schema + "." + table, Integer.class);
    }

    @Test
    void realMigrationAndNonOwnerGuardsProtectEveryBusinessTable() {
        assertThat(jdbc.queryForObject("SELECT current_user", String.class)).isEqualTo(role);
        app.getBean(OrderDatabaseRoleGuard.class).verify();
        app.getBean(OrderSchemaGuard.class).verify();
        var protectedTables = root.queryForList(
                "SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace"
                        + " WHERE n.nspname=? AND c.relrowsecurity AND c.relforcerowsecurity",
                String.class,
                schema);
        assertThat(protectedTables).containsExactlyInAnyOrder(
                "orders",
                "order_item_approvals",
                "order_item_approval_uses",
                "order_discount_approval_uses",
                "order_refund_approval_uses",
                "reservation_windows",
                "table_reservations",
                "order_table_epochs",
                "order_items",
                "order_send_batches",
                "order_send_parts",
                "order_operations",
                "order_outbox",
                "order_queue_counters",
                "order_contacts",
                "order_contact_audit",
                "order_discounts",
                "order_line_discounts",
                "order_service_fees",
                "order_payments",
                "order_vietqr_sessions",
                "order_vietqr_requests",
                "order_vietqr_transfers",
                "order_shift_seals",
                "order_refunds");
    }

    @Test
    void closingBlocksOnDraftAndSerializesLateCreatesPerBranch() throws Exception {
        var url = "/internal/v1/orders/shifts/" + UUID.randomUUID() + "/seal";
        mvc.perform(post(url).header("X-Internal-Secret", "qa-business-gateway")
                        .header("X-Tenant-Id", tenant).header("X-Branch-Id", branch))
                .andExpect(status().isForbidden());
        mvc.perform(post(url).header("X-Internal-Secret", "qa-business-gateway")
                        .header("X-Tenant-Id", tenant).header("X-Branch-Id", branch)
                        .header("X-Cashflow-Credential", "qa-shift-pair"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.orders").value(0));
        var gate = app.getBean(OrderShiftSeal.class);
        var active = UUID.randomUUID();
        assertThat(as(scope, () -> gate.summary(active, false)).orders()).isZero();
        takeaway(active);
        assertThatThrownBy(() -> as(scope, () -> gate.summary(active, false)))
                .isInstanceOfSatisfying(OrderShiftSeal.PendingOrders.class, ex -> {
                    assertThat(ex.details().shiftId()).isEqualTo(active);
                    assertThat(ex.details().orders()).singleElement().satisfies(row -> {
                        assertThat(row.reason()).isEqualTo("DRAFT");
                        assertThat(row.queueNo()).isNotBlank();
                        assertThat(row.tableId()).isNull();
                    });
                });
        assertThatThrownBy(() -> as(scope, () -> gate.seal(active))).hasMessage("SHIFT_ORDERS_PENDING");
        takeaway(active);
        var empty = UUID.randomUUID();
        var first = as(scope, () -> gate.seal(empty));
        assertThat(first.orders()).isZero();
        assertThat(first.dineInOrders()).isZero();
        assertThat(first.takeawayOrders()).isZero();
        create(UUID.randomUUID());
        takeaway(shift);
        root.update("UPDATE " + schema + ".orders SET status='CANCELLED' WHERE shift_id=?", shift);
        var mixed = as(scope, () -> gate.seal(shift));
        assertThat(mixed.orders()).isEqualTo(2);
        assertThat(mixed.cancelled()).isEqualTo(2);
        assertThat(mixed.dineInOrders()).isOne();
        assertThat(mixed.takeawayOrders()).isOne();
        assertThat(as(scope, () -> gate.seal(empty))).isEqualTo(first);
        assertThatThrownBy(() -> takeaway(empty)).hasMessage("SHIFT_SEALED");
        var race = UUID.randomUUID();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var start = new CyclicBarrier(2);
            var submit = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                try {
                    takeaway(race);
                    return "CREATED";
                } catch (OrderFailure failure) {
                    return failure.getMessage();
                }
            });
            var close = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                try {
                    as(scope, () -> gate.seal(race));
                    return "SEALED";
                } catch (OrderFailure failure) {
                    return failure.getMessage();
                }
            });
            assertThat(submit.get() + "/" + close.get())
                    .isIn("CREATED/SHIFT_ORDERS_PENDING", "SHIFT_SEALED/SEALED");
        }
        var foreign = new OrderScope(tenant, UUID.randomUUID(), actor, scope.role());
        as(foreign, () -> transactions.write(sql -> {
            OrderShiftSeal.requireWritable(sql, empty);
            return true;
        }));
    }

    @Test
    void createDraftAtomicallyClaimsTableAndEnqueuesProjection() {
        var result = create(UUID.randomUUID());
        assertThat(result.order().holdsTable()).isTrue();
        assertThat(result.order().status()).isEqualTo(Order.Status.DRAFT);
        assertThat(count("order_outbox")).isEqualTo(1);
        assertThat(count("order_send_parts")).isZero();
        as(
                scope,
                () -> {
                    assertThat(service.get(result.order().orderId())).isEqualTo(result.order());
                    return null;
                });
    }

    @Test
    void concurrentCreatesHaveExactlyOneTableOwner() throws Exception {
        UUID table = UUID.randomUUID();
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var tasks = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 2; i++) {
                tasks.add(
                        pool.submit(
                                () -> {
                                    gate.await();
                                    try {
                                        create(table);
                                        return true;
                                    } catch (OrderFailure ex) {
                                        assertThat(ex.code())
                                                .isEqualTo("ORDER_OR_TABLE_ALREADY_CLAIMED");
                                        return false;
                                    }
                                }));
            }
            gate.countDown();
            int successes =
                    (tasks.get(0).get(20, TimeUnit.SECONDS) ? 1 : 0)
                            + (tasks.get(1).get(20, TimeUnit.SECONDS) ? 1 : 0);
            assertThat(successes).isEqualTo(1);
        }
        assertThat(count("orders")).isEqualTo(1);
        assertThat(count("order_operations")).isEqualTo(1);
        assertThat(count("order_outbox")).isEqualTo(1);
    }

    @Test
    void draftDiscardRecordsActorOnceAndRequiresReason() {
        UUID id = create(UUID.randomUUID()).order().orderId();
        for (String invalid : new String[]{null, "  ", "x".repeat(251)}) {
            assertThatThrownBy(() -> as(scope, () -> service.discard(id, 0, "drop", invalid)))
                    .hasMessage("INVALID_DISCARD_REASON");
        }
        var result = as(scope, () -> service.discard(id, 0, "drop", " Nhầm bàn "));
        assertThat(as(scope, () -> service.discard(id, 0, "drop", "Nhầm bàn")).order().version())
                .isEqualTo(result.order().version());
        assertThatThrownBy(() -> as(scope, () -> service.discard(id, 0, "drop", "Khác")))
                .hasMessage("IDEMPOTENCY_PAYLOAD_MISMATCH");
        var filter = new OrderLookup.Filters(null, null, Order.Status.CANCELLED, null, null, null, null, null);
        var row = as(role(OrderScope.Role.OWNER), () -> service.lookup(false, "", 0, filter)).getFirst();
        assertThat(row.draftDiscard().actorId()).isEqualTo(scope.userId());
        assertThat(row.draftDiscard().reason()).isEqualTo("Nhầm bàn");
        assertThat(row.draftDiscard().occurredAt()).isNotNull();
        assertThat(row.cancellations()).isEmpty();
    }

    @Test
    void discardReleasesClaimAndEpochFencesPreviousOccupant() {
        UUID table = UUID.randomUUID();
        var a = create(table);
        long first = as(scope, () -> repository.get(a.order().orderId()).claimEpoch());
        as(scope, () -> service.discard(a.order().orderId(), 0, "discard", "Duplicate"));
        var b = create(table);
        long next = as(scope, () -> repository.get(b.order().orderId()).claimEpoch());
        assertThat(next).isGreaterThan(first);
        assertThat(
                        root.queryForObject(
                                "SELECT count(*) FROM " + schema + ".orders WHERE holds_table",
                                Integer.class))
                .isEqualTo(1);
    }

    @Test
    void replayPrecedesStaleVersionAndDoesNotCallUnavailableOwner() {
        var a = create(UUID.randomUUID());
        var added = as(scope, () -> service.add(a.order().orderId(), 0, "add", item()));
        owners.unavailable = true;
        assertThat(as(scope, () -> service.add(a.order().orderId(), 0, "add", item())))
                .isEqualTo(added);
        assertThat(count("order_items")).isEqualTo(1);
        assertThat(count("order_outbox")).isEqualTo(2);
        assertThatThrownBy(
                        () ->
                                as(
                                        scope,
                                        () ->
                                                service.add(
                                                        a.order().orderId(),
                                                        0,
                                                        "add",
                                                        new ItemInput(
                                                                variant, 3, List.of(), null))))
                .hasMessage("IDEMPOTENCY_PAYLOAD_MISMATCH");
    }

    @Test
    void staleMutationAndDependencyFailureRollBackAllWrites() {
        var a = create(UUID.randomUUID());
        var b = add(a);
        assertThatThrownBy(
                        () -> as(scope, () -> service.add(a.order().orderId(), 0, "stale", item())))
                .hasMessage("STALE_ORDER_VERSION");
        owners.unavailable = true;
        assertThatThrownBy(
                        () ->
                                as(
                                        scope,
                                        () ->
                                                service.send(
                                                        a.order().orderId(),
                                                        1,
                                                        "send",
                                                        new Send(
                                                                List.of(
                                                                        b.order()
                                                                                .items()
                                                                                .getFirst()
                                                                                .orderItemId())))))
                .hasMessage("DEPENDENCY_UNAVAILABLE");
        assertThat(count("order_send_parts")).isZero();
        assertThat(count("order_operations")).isEqualTo(2);
        assertThat(as(scope, () -> service.get(a.order().orderId()).version())).isEqualTo(1);
    }

    @Test
    void multipleBatchesPersistOldRecipeSnapshotAndImmutableSourceParts() {
        var a = send(add(create(UUID.randomUUID())));
        owners.recipeVersion = 2;
        var b = send(add(a));
        var loaded = as(scope, () -> service.get(b.order().orderId()));
        assertThat(loaded.batches()).hasSize(2);
        assertThat(
                        loaded.batches()
                                .getFirst()
                                .parts()
                                .getFirst()
                                .references()
                                .recipes()
                                .getFirst()
                                .recipeId())
                .isEqualTo(owners.recipe1);
        assertThat(
                        loaded.batches()
                                .getLast()
                                .parts()
                                .getFirst()
                                .references()
                                .recipes()
                                .getFirst()
                                .recipeId())
                .isEqualTo(owners.recipe2);
        assertThat(count("order_send_parts")).isEqualTo(2);
        assertThatThrownBy(
                        () ->
                                root.update(
                                        "UPDATE "
                                                + schema
                                                + ".order_send_parts SET"
                                                + " recipe_reference_set='{}'::jsonb"))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void duplicateSendKeyNeverCreatesNewPartsOrKitchenEvents() {
        var a = add(create(UUID.randomUUID()));
        var input = new Send(List.of(a.order().items().getFirst().orderItemId()));
        var sent = as(scope, () -> service.send(a.order().orderId(), 1, "send", input));
        owners.unavailable = true;
        assertThat(as(scope, () -> service.send(a.order().orderId(), 1, "send", input)))
                .isEqualTo(sent);
        assertThat(count("order_send_parts")).isEqualTo(1);
        assertThat(
                        root.queryForObject(
                                "SELECT count(*) FROM "
                                        + schema
                                        + ".order_outbox WHERE target='KITCHEN'",
                                Integer.class))
                .isEqualTo(1);
    }

    @Test
    void simultaneousRetriesReturnTheSameCommittedOperation() throws Exception {
        var a = add(create(UUID.randomUUID()));
        var input = new Send(List.of(a.order().items().getFirst().orderItemId()));
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Result> task =
                    () -> {
                        gate.await();
                        return as(
                                scope,
                                () -> service.send(a.order().orderId(), 1, "same-send", input));
                    };
            var first = pool.submit(task);
            var second = pool.submit(task);
            gate.countDown();
            assertThat(first.get(20, TimeUnit.SECONDS)).isEqualTo(second.get(20, TimeUnit.SECONDS));
        }
        assertThat(count("order_send_parts")).isEqualTo(1);
        assertThat(count("order_send_batches")).isEqualTo(1);
    }

    @Test
    void nativeRlsAndScopedForeignKeysRejectCrossBranchAndTenant() {
        var a = add(create(UUID.randomUUID()));
        for (var other :
                List.of(
                        new OrderScope(tenant, UUID.randomUUID(), actor, OrderScope.Role.CASHIER),
                        new OrderScope(
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                actor,
                                OrderScope.Role.CASHIER))) {
            assertThatThrownBy(() -> as(other, () -> service.get(a.order().orderId())))
                    .hasMessage("RESOURCE_NOT_FOUND");
            as(
                    other,
                    () ->
                            transactions.read(
                                    sql -> {
                                        assertThat(
                                                        sql.queryForObject(
                                                                "SELECT count(*) FROM orders",
                                                                Integer.class))
                                                .isZero();
                                        return null;
                                    }));
            assertThatThrownBy(
                            () ->
                                    as(
                                            other,
                                            () ->
                                                    transactions.write(
                                                            sql ->
                                                                    sql.update(
                                                                            "INSERT INTO"
                                                                                + " order_send_batches"
                                                                                + " VALUES(?,?,?,?,CURRENT_TIMESTAMP,'{}'::jsonb)",
                                                                            UUID.randomUUID(),
                                                                            other.tenantId(),
                                                                            other.branchId(),
                                                                            a.order().orderId()))))
                    .isInstanceOf(DataAccessException.class);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class)).isZero();
    }

    @Test
    void paidItemLocksFinancialFieldsButKitchenProgressPersists() {
        var a = add(create(UUID.randomUUID()));
        as(
                scope,
                () -> {
                    var stored = repository.get(a.order().orderId());
                    stored.order().markPaid(stored.order().totals().gross());
                    return repository.save(stored, 1);
                });
        var paid = as(scope, () -> service.get(a.order().orderId()));
        assertThatThrownBy(
                        () -> as(scope, () -> service.add(paid.orderId(), 2, "forbidden", item())))
                .hasMessage("FINANCIAL_DATA_LOCKED");
        var sent =
                as(
                        scope,
                        () ->
                                service.send(
                                        paid.orderId(),
                                        2,
                                        "paid-send",
                                        new Send(List.of(paid.items().getFirst().orderItemId()))));
        as(
                scope,
                () -> {
                    var stored = repository.get(paid.orderId());
                    stored.order()
                            .progress(
                                    paid.items().getFirst().orderItemId(),
                                    Order.Progress.IN_PROGRESS);
                    return repository.save(stored, sent.order().version());
                });
        assertThat(as(scope, () -> service.get(paid.orderId()).totals())).isEqualTo(paid.totals());
        assertThat(as(scope, () -> service.get(paid.orderId()).holdsTable())).isTrue();
        assertThatThrownBy(() -> root.update("UPDATE " + schema + ".order_items SET quantity=999"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(
                        () ->
                                root.update(
                                        "UPDATE "
                                                + schema
                                                + ".orders SET paid_snapshot='{}'::jsonb"))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void durableAckAndLeaseTokenAreRequiredAndRetriesKeepPayload() {
        create(UUID.randomUUID());
        var worker =
                new OrderOutbox(
                        transactions, new OrderJobExecutor(tenant + ":" + branch), owners, "", 2);
        var first = as(scope, worker::claim);
        assertThat(first).isNotNull();
        assertThat(as(scope, worker::claim)).isNull();
        var forged =
                new OrderOutbox.Leased(
                        first.eventId(),
                        first.target(),
                        first.payload(),
                        UUID.randomUUID(),
                        first.attempts(),
                        first.actorId(),
                        first.actorRole());
        assertThat(as(scope, () -> worker.complete(forged, null))).isFalse();
        assertThat(as(scope, () -> worker.complete(first, "DEPENDENCY_UNAVAILABLE"))).isTrue();
        root.update("UPDATE " + schema + ".order_outbox SET next_attempt_at=CURRENT_TIMESTAMP");
        var second = as(scope, worker::claim);
        assertThat(second.eventId()).isEqualTo(first.eventId());
        assertThat(second.payload()).isEqualTo(first.payload());
        assertThat(as(scope, () -> worker.complete(first, null))).isFalse();
        assertThat(as(scope, () -> worker.complete(second, null))).isTrue();
        assertThat(as(scope, worker::claim)).isNull();
    }

    @Test
    void exhaustedDeliveryIsVisibleAndDoesNotAcknowledgeTheOperation() {
        var sent = send(add(create(UUID.randomUUID())));
        var worker =
                new OrderOutbox(
                        transactions, new OrderJobExecutor(tenant + ":" + branch), owners, "", 1);
        as(
                scope,
                () -> {
                    OrderOutbox.Leased leased;
                    while ((leased = worker.claim()) != null) {
                        worker.complete(leased, "DEPENDENCY_UNAVAILABLE");
                    }
                    var operation = service.operation(sent.order().orderId(), sent.operationId());
                    assertThat(operation.status()).isEqualTo("ATTENTION_REQUIRED");
                    assertThat(operation.deliveries())
                            .allMatch(d -> d.quarantined() && !d.acknowledged());
                    return null;
                });
    }

    @Test
    void httpThroughRealSecurityChainCannotReadOrMutateOtherScope() throws Exception {
        var a = send(add(create(UUID.randomUUID())));
        String path = "/api/v1/orders/" + a.order().orderId();
        String itemPath = path + "/items/" + a.order().items().getFirst().orderItemId();
        for (var other :
                List.of(
                        new OrderScope(tenant, UUID.randomUUID(), actor, OrderScope.Role.CASHIER),
                        new OrderScope(
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                actor,
                                OrderScope.Role.WAITER))) {
            var requests =
                    List.of(
                            get(path),
                            get(path + "/operations/" + a.operationId()),
                            post(path + "/items").content(json.writeValueAsString(item())),
                            put(itemPath).content(json.writeValueAsString(item())),
                            delete(itemPath),
                            post(path + "/discard"),
                            post(path + "/send-to-kitchen")
                                    .content(
                                            json.writeValueAsString(
                                                    new Send(
                                                            List.of(
                                                                    a.order()
                                                                            .items()
                                                                            .getFirst()
                                                                            .orderItemId())))));
            for (var request : requests) {
                mvc.perform(
                                request.header("X-Internal-Secret", "qa-business-gateway")
                                        .header("X-Tenant-Id", other.tenantId())
                                        .header("X-Branch-Id", other.branchId())
                                        .header("X-User-Id", actor)
                                        .header("X-User-Role", other.role().name())
                                        .header("Idempotency-Key", "cross")
                                        .header("If-Match", "\"2\"")
                                        .contentType("application/json"))
                        .andExpect(status().isNotFound())
                        .andExpect(jsonPath("$.errors.errorCode").value("RESOURCE_NOT_FOUND"));
            }
        }
        assertThat(count("order_items")).isEqualTo(1);
        assertThat(count("order_operations")).isEqualTo(3);
    }

    static Result takeaway(UUID shiftId) {
        return as(
                scope,
                () ->
                        service.create(
                                UUID.randomUUID().toString(),
                                new Create(
                                        UUID.randomUUID(),
                                        shiftId,
                                        null,
                                        Order.Source.POS,
                                        Order.Type.TAKEAWAY)));
    }

    static OrderScope role(OrderScope.Role role) {
        return new OrderScope(tenant, branch, actor, role);
    }

    @Test
    void takeawayNumbersContinueAcrossShiftsAndNeverTouchTable() throws Exception {
        var first = takeaway(shift);
        var second = takeaway(UUID.randomUUID());
        assertThat(first.order().queueNo()).isEqualTo("001");
        assertThat(second.order().queueNo()).isEqualTo("002");
        owners.currentCounter = owners.activeCounter = UUID.randomUUID();
        var queue = as(scope, service::takeawayQueue);
        assertThat(queue).extracting(row -> row.queueNo()).containsExactly("001", "002");
        var outsider = new OrderScope(UUID.randomUUID(), branch, actor, scope.role());
        var hidden = orderHttp("takeaway-queue", 0, "queue", null, outsider, "GET");
        assertThat(hidden.statusCode()).isEqualTo(200);
        assertThat(json.readTree(hidden.body()).path("data").size()).isZero();
        var visible = orderHttp("takeaway-queue", 0, "queue", null, scope, "GET");
        assertThat(visible.statusCode()).isEqualTo(200);
        assertThat(json.readTree(visible.body()).path("data").size()).isEqualTo(2);
        assertThat(as(role(OrderScope.Role.OWNER), service::takeawayQueue)).isEmpty();
        assertThatThrownBy(() -> as(role(OrderScope.Role.WAITER), service::takeawayQueue))
                .hasMessage("FORBIDDEN");
        var foreign = new OrderScope(tenant, UUID.randomUUID(), actor, scope.role());
        assertThat(as(foreign, service::takeawayQueue)).isEmpty();
        owners.currentCounter = UUID.randomUUID();
        assertThat(as(scope, service::takeawayQueue)).isEmpty();
        owners.revokedCounter = owners.activeCounter;
        assertThat(as(role(OrderScope.Role.MANAGER), service::takeawayQueue)).isEqualTo(queue);
        assertThat(as(scope, service::takeawayQueue)).isEmpty();
        owners.shiftStatus = "CLOSED";
        assertThat(as(role(OrderScope.Role.OWNER), service::takeawayQueue)).isEmpty();
        owners.shiftStatus = "OPEN";
        owners.revokedCounter = owners.currentCounter = owners.activeCounter = null;
        assertThat(first.order().tableId()).isNull();
        assertThat(first.order().holdsTable()).isFalse();
        assertThat(count("order_table_epochs")).isZero();
        assertThat(count("order_outbox")).isZero();
        assertThat(owners.tableCalls).hasValue(0);
        var sent = send(add(first));
        assertThat(sent.order().queueNo()).isEqualTo("001");
        var operation =
                as(scope, () -> service.operation(first.order().orderId(), sent.operationId()));
        assertThat(operation.deliveries()).hasSize(1);
        assertThat(operation.deliveries().getFirst().target()).isEqualTo("KITCHEN");
        var payload =
                json.readTree(
                        root.queryForObject(
                                "SELECT payload::text FROM " + schema + ".order_outbox",
                                String.class));
        assertThat(payload.path("schemaVersion").asInt()).isEqualTo(2);
        assertThat(payload.path("queueNo").asText()).isEqualTo("001");
        assertThat(payload.path("orderType").asText()).isEqualTo("TAKEAWAY");
        assertThat(owners.tableCalls).hasValue(0);
    }

    @Test
    void manyDevicesAllocateUniqueDailyNumbersAtomically() throws Exception {
        try (var pool = Executors.newFixedThreadPool(4)) {
            var futures = new ArrayList<Future<Result>>();
            for (int i = 0; i < 12; i++) {
                futures.add(pool.submit(() -> takeaway(UUID.randomUUID())));
            }
            var numbers = new HashSet<String>();
            for (var future : futures) {
                numbers.add(future.get(30, TimeUnit.SECONDS).order().queueNo());
            }
            assertThat(numbers).hasSize(12).contains("001", "012");
        }
        assertThat(count("orders")).isEqualTo(12);
        assertThat(count("order_queue_counters")).isEqualTo(1);
        assertThat(count("order_table_epochs")).isZero();
    }

    @Test
    void concurrentTakeawayReplayOnlyAllocatesOneNumber() throws Exception {
        var input =
                new Create(UUID.randomUUID(), shift, null, Order.Source.POS, Order.Type.TAKEAWAY);
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Result> task =
                    () -> {
                        gate.await();
                        return as(scope, () -> service.create("same-takeaway", input));
                    };
            var a = pool.submit(task);
            var b = pool.submit(task);
            gate.countDown();
            assertThat(a.get(20, TimeUnit.SECONDS)).isEqualTo(b.get(20, TimeUnit.SECONDS));
        }
        assertThat(count("orders")).isEqualTo(1);
        assertThat(
                        root.queryForObject(
                                "SELECT last_value FROM " + schema + ".order_queue_counters",
                                Long.class))
                .isEqualTo(1L);
    }

    @Test
    void numberExpandsBeyondThreeDigitsAndExhaustionNeverWraps() {
        owners.queueStart = 999;
        owners.queueLimit = 1000;
        assertThat(takeaway(shift).order().queueNo()).isEqualTo("999");
        assertThat(takeaway(shift).order().queueNo()).isEqualTo("1000");
        assertThatThrownBy(() -> takeaway(shift)).hasMessage("QUEUE_NUMBER_EXHAUSTED");
        assertThat(count("orders")).isEqualTo(2);
        assertThat(count("order_operations")).isEqualTo(2);
        assertThat(
                        root.queryForObject(
                                "SELECT last_value FROM " + schema + ".order_queue_counters",
                                Long.class))
                .isEqualTo(1000L);
        owners.queueStart = 1;
        assertThatThrownBy(() -> takeaway(shift)).hasMessage("QUEUE_POLICY_CHANGED");
    }

    @Test
    void failedCreateRollsBackQueueAllocationAndDoesNotConsumeANumber() {
        var first = takeaway(shift);
        assertThatThrownBy(
                        () ->
                                as(
                                        scope,
                                        () ->
                                                service.create(
                                                        "duplicate-id",
                                                        new Create(
                                                                first.order().orderId(),
                                                                shift,
                                                                null,
                                                                Order.Source.POS,
                                                                Order.Type.TAKEAWAY))))
                .hasMessage("ORDER_OR_TABLE_ALREADY_CLAIMED");
        assertThat(takeaway(shift).order().queueNo()).isEqualTo("002");
        assertThat(count("order_operations")).isEqualTo(2);
    }

    @Test
    void disabledBranchAndWaiterCannotCreateOrReplayTakeawayMutations() {
        owners.takeawayEnabled = false;
        assertThatThrownBy(() -> takeaway(shift)).hasMessage("TAKEAWAY_DISABLED");
        assertThat(count("orders")).isZero();
        owners.takeawayEnabled = true;
        var input =
                new Create(UUID.randomUUID(), shift, null, Order.Source.POS, Order.Type.TAKEAWAY);
        var created = as(scope, () -> service.create("create-takeaway", input));
        assertThatThrownBy(
                        () ->
                                as(
                                        role(OrderScope.Role.WAITER),
                                        () -> service.create("create-takeaway", input)))
                .hasMessage("FORBIDDEN");
        var added =
                as(scope, () -> service.add(created.order().orderId(), 0, "add-takeaway", item()));
        assertThatThrownBy(
                        () ->
                                as(
                                        role(OrderScope.Role.WAITER),
                                        () ->
                                                service.add(
                                                        created.order().orderId(),
                                                        0,
                                                        "add-takeaway",
                                                        item())))
                .hasMessage("FORBIDDEN");
        assertThat(added.order().items()).hasSize(1);
    }

    @Test
    void legacyCreateHashAndPersistedReplayRemainCompatibleWithV1() throws Exception {
        var input = new Create(UUID.randomUUID(), shift, UUID.randomUUID(), Order.Source.POS);
        String oldPayload =
                "{\"orderId\":\""
                        + input.orderId()
                        + "\",\"shiftId\":\""
                        + shift
                        + "\",\"tableId\":\""
                        + input.tableId()
                        + "\",\"source\":\"POS\"}";
        assertThat(json.writeValueAsString(input)).isEqualTo(oldPayload);
        String oldHash =
                HexFormat.of()
                        .formatHex(
                                MessageDigest.getInstance("SHA-256")
                                        .digest(
                                                ("CREATE\n" + oldPayload)
                                                        .getBytes(StandardCharsets.UTF_8)));
        var created = as(scope, () -> service.create("old-key", input));
        var replay = (ObjectNode) json.readTree(json.writeValueAsString(created));
        var view = (ObjectNode) replay.get("order");
        view.remove("orderType");
        view.remove("queueNo");
        view.remove("businessDate");
        root.update(
                "UPDATE " + schema + ".order_operations SET request_hash=?,response=?::jsonb",
                oldHash,
                json.writeValueAsString(replay));
        owners.unavailable = true;
        assertThat(as(scope, () -> service.create("old-key", input))).isEqualTo(created);
        assertThat(count("orders")).isEqualTo(1);
    }

    @Test
    void contactRequiresPublishedPolicyAndARealCleanupRoster() {
        var created = takeaway(shift);
        UUID id = created.order().orderId();
        assertThatThrownBy(
                        () ->
                                as(
                                        scope,
                                        () ->
                                                contacts.put(
                                                        id,
                                                        0,
                                                        new OrderContactService.Input(
                                                                null, "0900000000"))))
                .hasMessage("CONTACT_COLLECTION_DISABLED");
        assertThat(count("order_contacts")).isZero();
        owners.contactPublished = true;
        var disabled =
                new OrderContactService(
                        repository,
                        transactions,
                        owners,
                        new OrderContactAuthorities(new OrderJobExecutor(""), ""));
        assertThatThrownBy(
                        () ->
                                as(
                                        scope,
                                        () ->
                                                disabled.put(
                                                        id,
                                                        0,
                                                        new OrderContactService.Input(
                                                                null, "0900000000"))))
                .hasMessage("CONTACT_CLEANUP_NOT_CONFIGURED");
        var window = app.getBean(OrderContactWindow.class);
        var off = new OrderContactWindow(repository, owners, new OrderContactAuthorities(new OrderJobExecutor(""), ""));
        assertThatThrownBy(() -> as(scope, () -> off.window(id))).hasMessage("CONTACT_CLEANUP_NOT_CONFIGURED");
        owners.contactPublished = false;
        assertThatThrownBy(() -> as(scope, () -> window.window(id))).hasMessage("CONTACT_COLLECTION_DISABLED");
        owners.contactPublished = true;
        owners.activeCounter = owners.currentCounter = UUID.randomUUID();
        assertThat(as(scope, () -> window.window(id))).isEqualTo(new OrderContactWindow.ContactWindow(7, 0));
        assertThatThrownBy(() -> as(role(OrderScope.Role.MANAGER), () -> window.window(id))).hasMessage("FORBIDDEN");
        owners.currentCounter = UUID.randomUUID();
        assertThatThrownBy(() -> as(scope, () -> window.window(id))).hasMessage("ACTIVE_ORIGINAL_COUNTER_REQUIRED");
        assertThat(as(scope, () -> contacts.put(id, 0, new OrderContactService.Input(null, null))))
                .isZero();
    }

    @Test
    void contactHasSeparatePermissionsAndNeverLeaksIntoOrderReplayOrKitchen() {
        owners.contactPublished = true;
        var created = takeaway(shift);
        UUID id = created.order().orderId();
        int version =
                as(
                        role(OrderScope.Role.MANAGER),
                        () ->
                                contacts.put(
                                        id,
                                        0,
                                        new OrderContactService.Input("Khách A", "0900000000")));
        assertThat(as(role(OrderScope.Role.OWNER), () -> contacts.get(id).contact().phone()))
                .isEqualTo("0900000000");
        for (var role : List.of(OrderScope.Role.WAITER, OrderScope.Role.KITCHEN)) {
            assertThatThrownBy(() -> as(role(role), () -> contacts.get(id)))
                    .hasMessage("FORBIDDEN");
            assertThatThrownBy(
                            () ->
                                    as(
                                            role(role),
                                            () ->
                                                    contacts.put(
                                                            id,
                                                            version,
                                                            new OrderContactService.Input(
                                                                    null, "0900000001"))))
                    .hasMessage("FORBIDDEN");
        }
        assertThatThrownBy(
                        () ->
                                as(
                                        role(OrderScope.Role.OWNER),
                                        () ->
                                                contacts.put(
                                                        id,
                                                        version,
                                                        new OrderContactService.Input(
                                                                null, "0900000001"))))
                .hasMessage("FORBIDDEN");
        var current = new Result(as(scope, () -> service.get(id)), null);
        var sent = send(add(current));
        assertThat(json.writeValueAsString(sent)).doesNotContain("0900000000", "Khách A");
        assertThat(
                        root.queryForObject(
                                "SELECT string_agg(response::text,'') FROM "
                                        + schema
                                        + ".order_operations",
                                String.class))
                .doesNotContain("0900000000", "Khách A");
        assertThat(
                        root.queryForObject(
                                "SELECT string_agg(payload::text,'') FROM "
                                        + schema
                                        + ".order_outbox",
                                String.class))
                .doesNotContain("0900000000", "Khách A");
        assertThat(
                        root.queryForObject(
                                "SELECT string_agg(row_to_json(a)::text,'') FROM "
                                        + schema
                                        + ".order_contact_audit a",
                                String.class))
                .doesNotContain("0900000000", "Khách A");
        assertThat(new OrderContactService.Input(null, "0900000000").toString())
                .doesNotContain("0900000000");
    }

    @Test
    void retentionStartsAtCancellationAndBlocksEditsButAllowsEarlyDeletion() {
        owners.contactPublished = true;
        var created = takeaway(shift);
        UUID id = created.order().orderId();
        int version =
                as(scope, () -> contacts.put(id, 0, new OrderContactService.Input("Khách", null)));
        assertThat(as(scope, () -> contacts.get(id).contact().contactExpiresAt())).isNull();
        as(scope, () -> service.discard(id, version, "discard-contact", "Duplicate"));
        Instant completed =
                root.queryForObject(
                                "SELECT completed_at FROM " + schema + ".orders", Timestamp.class)
                        .toInstant();
        var read = as(scope, () -> contacts.get(id));
        assertThat(read.contact().contactExpiresAt()).isEqualTo(completed.plus(Duration.ofDays(7)));
        assertThatThrownBy(
                        () ->
                                root.update(
                                        "UPDATE "
                                                + schema
                                                + ".order_contacts SET contact_expires_at=NULL"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(
                        () ->
                                as(
                                        scope,
                                        () ->
                                                contacts.put(
                                                        id,
                                                        read.version(),
                                                        new OrderContactService.Input(
                                                                "Không được sửa", null))))
                .hasMessage("ORDER_ALREADY_COMPLETED");
        as(scope, () -> contacts.remove(id, read.version()));
        assertThat(count("orders")).isEqualTo(1);
        assertThat(count("order_contacts")).isZero();
        assertThat(as(scope, () -> service.get(id).status())).isEqualTo(Order.Status.CANCELLED);
    }

    @Test
    void paidDoesNotStartRetentionButServingDoes() {
        owners.contactPublished = true;
        var created = takeaway(shift);
        UUID id = created.order().orderId();
        as(scope, () -> contacts.put(id, 0, new OrderContactService.Input(null, "0900000000")));
        var withItem = add(new Result(as(scope, () -> service.get(id)), null));
        as(
                scope,
                () -> {
                    var stored = repository.get(id);
                    stored.order().markPaid(stored.order().totals().gross());
                    return repository.save(stored, stored.version());
                });
        assertThat(as(scope, () -> contacts.get(id).contact().contactExpiresAt())).isNull();
        var sent = send(new Result(as(scope, () -> service.get(id)), null));
        UUID itemId = sent.order().items().getFirst().orderItemId();
        as(
                scope,
                () -> {
                    var stored = repository.get(id);
                    stored.order().progress(itemId, Order.Progress.IN_PROGRESS);
                    stored.order().progress(itemId, Order.Progress.DONE);
                    stored.order().progress(itemId, Order.Progress.SERVED);
                    return repository.save(stored, stored.version());
                });
        assertThat(as(scope, () -> contacts.get(id).contact().contactExpiresAt())).isNotNull();
        var paid = as(scope, () -> service.get(id).totals());
        int version = as(scope, () -> service.get(id).version());
        as(scope, () -> contacts.remove(id, version));
        assertThat(as(scope, () -> service.get(id).totals())).isEqualTo(paid);
    }

    @Test
    void expiredContactIsHiddenAndScopedCleanupIsRetrySafe() {
        owners.contactPublished = true;
        var created = takeaway(shift);
        UUID id = created.order().orderId();
        as(scope, () -> contacts.put(id, 0, new OrderContactService.Input(null, "0900000000")));
        root.update(
                "UPDATE "
                        + schema
                        + ".order_contacts SET contact_expires_at=CURRENT_TIMESTAMP-interval '1"
                        + " second'");
        assertThatThrownBy(() -> as(scope, () -> contacts.get(id)))
                .hasMessage("RESOURCE_NOT_FOUND");
        var other = new OrderScope(tenant, UUID.randomUUID(), actor, OrderScope.Role.CASHIER);
        assertThat(as(other, contacts::purgeExpired)).isZero();
        assertThat(count("order_contacts")).isEqualTo(1);
        assertThat(as(scope, contacts::purgeExpired)).isEqualTo(1);
        assertThat(as(scope, contacts::purgeExpired)).isZero();
        assertThat(count("order_contacts")).isZero();
        assertThat(count("orders")).isEqualTo(1);
        assertThat(
                        root.queryForObject(
                                "SELECT count(*) FROM "
                                        + schema
                                        + ".order_contact_audit WHERE action='EXPIRE'",
                                Integer.class))
                .isEqualTo(1);
    }

    @Test
    void contactHttpEnforcesEtagNoStoreAndCrossScope() throws Exception {
        owners.contactPublished = true;
        var created = takeaway(shift);
        String path = "/api/v1/orders/" + created.order().orderId() + "/contact";
        mvc.perform(
                        put(path)
                                .header("X-Internal-Secret", "qa-business-gateway")
                                .header("X-Tenant-Id", tenant)
                                .header("X-Branch-Id", branch)
                                .header("X-User-Id", actor)
                                .header("X-User-Role", "CASHIER")
                                .header("If-Match", "\"0\"")
                                .contentType("application/json")
                                .content("{\"phone\":\"0900000000\"}"))
                .andExpect(status().isNoContent())
                .andExpect(header().string("ETag", "\"1\""));
        mvc.perform(
                        get(path)
                                .header("X-Internal-Secret", "qa-business-gateway")
                                .header("X-Tenant-Id", tenant)
                                .header("X-Branch-Id", branch)
                                .header("X-User-Id", actor)
                                .header("X-User-Role", "CASHIER"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"));
        for (String role : List.of("WAITER", "KITCHEN")) {
            mvc.perform(
                            get(path)
                                    .header("X-Internal-Secret", "qa-business-gateway")
                                    .header("X-Tenant-Id", tenant)
                                    .header("X-Branch-Id", branch)
                                    .header("X-User-Id", actor)
                                    .header("X-User-Role", role))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(
                        put(path)
                                .header("X-Internal-Secret", "qa-business-gateway")
                                .header("X-Tenant-Id", tenant)
                                .header("X-Branch-Id", branch)
                                .header("X-User-Id", actor)
                                .header("X-User-Role", "OWNER")
                                .header("If-Match", "\"1\"")
                                .contentType("application/json")
                                .content("{\"phone\":\"0900000000\"}"))
                .andExpect(status().isForbidden());
        for (var other :
                List.of(
                        new OrderScope(tenant, UUID.randomUUID(), actor, OrderScope.Role.CASHIER),
                        new OrderScope(
                                UUID.randomUUID(), branch, actor, OrderScope.Role.CASHIER))) {
            for (var request :
                    List.of(get(path), put(path).content("{\"name\":\"khác\"}"), delete(path))) {
                mvc.perform(
                                request.header("X-Internal-Secret", "qa-business-gateway")
                                        .header("X-Tenant-Id", other.tenantId())
                                        .header("X-Branch-Id", other.branchId())
                                        .header("X-User-Id", actor)
                                        .header("X-User-Role", "CASHIER")
                                        .header("If-Match", "\"1\"")
                                        .contentType("application/json"))
                        .andExpect(status().isNotFound());
            }
        }
        assertThat(count("order_contacts")).isEqualTo(1);
    }

    @Test
    void migrationUpgradePreservesLegacyOrdersAndDoesNotInventQueueNumbers() {
        String upgrade = "order_upgrade_" + UUID.randomUUID().toString().replace("-", "");
        root.execute("CREATE SCHEMA " + upgrade);
        try {
            Flyway.configure()
                    .dataSource(admin)
                    .schemas(upgrade)
                    .defaultSchema(upgrade)
                    .locations("classpath:db/migration")
                    .target("1")
                    .load()
                    .migrate();
            UUID id = UUID.randomUUID(), table = UUID.randomUUID();
            root.update(
                    "INSERT INTO "
                            + upgrade
                            + ".orders(order_id,tenant_id,branch_id,shift_id,table_id,source,status,"
                            + "holds_table,claim_epoch,version,created_by,created_at)"
                            + " VALUES(?,?,?,?,?,'POS','DRAFT',true,1,0,?,CURRENT_TIMESTAMP)",
                    id,
                    tenant,
                    branch,
                    shift,
                    table,
                    actor);
            String financial =
                    json.writeValueAsString(
                            VatCalculator.calculate(
                                    List.of(
                                            new VatCalculator.Basis(
                                                    UUID.randomUUID(),
                                                    new BigDecimal("108000"),
                                                    new BigDecimal("8")))));
            for (String status : List.of("PENDING", "PAID")) {
                root.update(
                        "INSERT INTO "
                                + upgrade
                                + ".orders(order_id,tenant_id,branch_id,shift_id,table_id,source,status,"
                                + "holds_table,claim_epoch,version,created_by,created_at,paid_snapshot)"
                                + " VALUES(?,?,?,?,?,'POS',?,true,1,3,?,CURRENT_TIMESTAMP,?::jsonb)",
                        UUID.randomUUID(),
                        tenant,
                        branch,
                        shift,
                        UUID.randomUUID(),
                        status,
                        actor,
                        status.equals("PAID") ? financial : null);
            }
            String event = "{\"eventId\":\"" + UUID.randomUUID() + "\",\"legacy\":true}";
            root.update(
                    "INSERT INTO "
                            + upgrade
                            + ".order_outbox(event_id,tenant_id,branch_id,order_id,target,payload,actor_id,actor_role,created_at)"
                            + " VALUES(?,?,?,?,'TABLE',?::jsonb,?,'CASHIER',CURRENT_TIMESTAMP)",
                    UUID.randomUUID(),
                    tenant,
                    branch,
                    id,
                    event,
                    actor);
            Flyway.configure()
                    .dataSource(admin)
                    .schemas(upgrade)
                    .defaultSchema(upgrade)
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();
            assertThat(
                            root.queryForObject(
                                    "SELECT count(*) FROM "
                                            + upgrade
                                            + ".orders WHERE order_type='DINE_IN' AND queue_no IS"
                                            + " NULL",
                                    Integer.class))
                    .isEqualTo(3);
            assertThat(
                            root.queryForObject(
                                    "SELECT table_id FROM " + upgrade + ".orders WHERE order_id=?",
                                    UUID.class,
                                    id))
                    .isEqualTo(table);
            assertThat(
                            json.readTree(
                                    root.queryForObject(
                                            "SELECT paid_snapshot::text FROM "
                                                    + upgrade
                                                    + ".orders WHERE status='PAID'",
                                            String.class)))
                    .isEqualTo(json.readTree(financial));
            assertThat(
                            root.queryForObject(
                                    "SELECT payload::text FROM " + upgrade + ".order_outbox",
                                    String.class))
                    .contains("legacy");
            assertThat(
                            root.queryForObject(
                                    "SELECT count(*) FROM " + upgrade + ".order_queue_counters",
                                    Integer.class))
                    .isZero();
        } finally {
            root.execute("DROP SCHEMA " + upgrade + " CASCADE");
        }
    }

    @Test
    void aNewBusinessDateHasItsOwnCounterWithoutResettingEarlierDates() {
        var date =
                as(
                        scope,
                        () ->
                                owners.takeawayPolicy()
                                        .queueContext(tenant, branch, Instant.now())
                                        .businessDate());
        root.update(
                "INSERT INTO " + schema + ".order_queue_counters VALUES(?,?,?,1,9999999999,50)",
                tenant,
                branch,
                date.minusDays(1));
        assertThat(takeaway(shift).order().queueNo()).isEqualTo("001");
        assertThat(
                        root.queryForObject(
                                "SELECT last_value FROM "
                                        + schema
                                        + ".order_queue_counters WHERE business_date=?",
                                Long.class,
                                date.minusDays(1)))
                .isEqualTo(50L);
        assertThat(count("order_queue_counters")).isEqualTo(2);
    }

    @Test
    void theTenDigitBoundaryCannotOverflowTheApprovedQueueNoField() {
        owners.queueStart = 9999999999L;
        owners.queueLimit = 9999999999L;
        assertThat(takeaway(shift).order().queueNo()).isEqualTo("9999999999");
        assertThatThrownBy(() -> takeaway(shift)).hasMessage("QUEUE_NUMBER_EXHAUSTED");
        assertThat(count("orders")).isEqualTo(1);
    }

    @Test
    void typeTableAndSourceCombinationsAreValidatedBeforeAllocation() {
        for (var input :
                List.of(
                        new Create(UUID.randomUUID(), shift, null, Order.Source.POS),
                        new Create(
                                UUID.randomUUID(),
                                shift,
                                UUID.randomUUID(),
                                Order.Source.POS,
                                Order.Type.TAKEAWAY),
                        new Create(
                                UUID.randomUUID(),
                                shift,
                                null,
                                Order.Source.WAITER_TABLET,
                                Order.Type.TAKEAWAY))) {
            assertThatThrownBy(
                            () ->
                                    as(
                                            scope,
                                            () ->
                                                    service.create(
                                                            UUID.randomUUID().toString(), input)))
                    .hasMessage("INVALID_ORDER_TYPE_TABLE");
        }
        assertThat(count("orders")).isZero();
        assertThat(count("order_queue_counters")).isZero();
        assertThat(owners.tableCalls).hasValue(0);
    }

    @Test
    void everyPartialPaymentCommitsItsOwnCashflowEventAndReplayNeverAddsAnother() {
        owners.unitPrice = new BigDecimal("100000");
        var draft = create(UUID.randomUUID());
        var ready =
                as(
                        scope,
                        () ->
                                service.add(
                                        draft.order().orderId(),
                                        draft.order().version(),
                                        "add",
                                        new ItemInput(variant, 1, List.of(), null)));
        var a = new PaymentInput("CASH", new BigDecimal("40000"), null);
        var first =
                as(
                        scope,
                        () ->
                                service.pay(
                                        ready.order().orderId(),
                                        ready.order().version(),
                                        "pay-a",
                                        a));
        assertThat(first.order().paidTotal()).isEqualByComparingTo("40000");
        assertThat(first.order().balanceDue()).isEqualByComparingTo("60000");
        assertThat(
                        root.queryForObject(
                                "SELECT count(*) FROM "
                                        + schema
                                        + ".order_outbox WHERE target='CASHFLOW'",
                                Integer.class))
                .isEqualTo(1);
        owners.unavailable =
                true; // A committed replay does not require a currently available owner.
        assertThat(
                        as(
                                scope,
                                () ->
                                        service.pay(
                                                ready.order().orderId(),
                                                ready.order().version(),
                                                "pay-a",
                                                a)))
                .isEqualTo(first);
        owners.unavailable = false;
        var second =
                as(
                        scope,
                        () ->
                                service.pay(
                                        first.order().orderId(),
                                        first.order().version(),
                                        "pay-b",
                                        new PaymentInput(
                                                "CARD",
                                                new BigDecimal("60000"),
                                                "external-card-test")));
        assertThat(second.order().status()).isEqualTo(Order.Status.PAID);
        assertThat(second.order().paidTotal()).isEqualByComparingTo("100000");
        assertThat(count("order_payments")).isEqualTo(2);
        var events =
                root.queryForList(
                        "SELECT payload FROM " + schema + ".order_outbox WHERE target='CASHFLOW'");
        assertThat(events).hasSize(2);
        for (var row : events) {
            var event =
                    json.readValue(
                            row.get("payload").toString(), OrderService.OrderPaidEvent.class);
            var payment =
                    second.order().payments().stream()
                            .filter(p -> p.paymentId().equals(event.paymentId()))
                            .findFirst()
                            .orElseThrow();
            assertThat(event.amount()).isEqualByComparingTo(payment.amount());
            assertThat(event.occurredAt()).isEqualTo(payment.paidAt());
        }
    }

    @Test
    void paymentRollbackLeavesNoPaymentCashflowEventOrReplay() {
        var ready = add(create(UUID.randomUUID()));
        assertThatThrownBy(
                        () ->
                                as(
                                        scope,
                                        () ->
                                                transactions.write(
                                                        sql -> {
                                                            service.pay(
                                                                    ready.order().orderId(),
                                                                    ready.order().version(),
                                                                    "rollback-pay",
                                                                    new PaymentInput(
                                                                            "CASH",
                                                                            BigDecimal.ONE,
                                                                            null));
                                                            throw new IllegalStateException(
                                                                    "rollback before commit");
                                                        })))
                .hasMessage("rollback before commit");
        assertThat(count("order_payments")).isZero();
        assertThat(
                        root.queryForObject(
                                "SELECT count(*) FROM "
                                        + schema
                                        + ".order_outbox WHERE target='CASHFLOW'",
                                Integer.class))
                .isZero();
        assertThat(
                        root.queryForObject(
                                "SELECT count(*) FROM "
                                        + schema
                                        + ".order_operations WHERE idempotency_key='rollback-pay'",
                                Integer.class))
                .isZero();
    }

    @Test
    void paymentRechecksOpenShiftAndDoesNotCommitWhenTheShiftClosed() {
        var ready = add(create(UUID.randomUUID()));
        owners.shiftStatus = "CLOSED";
        assertThatThrownBy(
                        () ->
                                as(
                                        scope,
                                        () ->
                                                service.pay(
                                                        ready.order().orderId(),
                                                        ready.order().version(),
                                                        "closed-shift",
                                                        new PaymentInput(
                                                                "CASH", BigDecimal.ONE, null))))
                .hasMessage("INVALID_OPEN_SHIFT");
        assertThat(count("order_payments")).isZero();
        assertThat(
                        root.queryForObject(
                                "SELECT count(*) FROM "
                                        + schema
                                        + ".order_outbox WHERE target='CASHFLOW'",
                                Integer.class))
                .isZero();
    }

    @Test
    void firstPaymentLocksFinancialMutationsButNotFurtherPaymentsOrKitchenProgress() {
        var ready = add(create(UUID.randomUUID()));
        var first =
                as(
                        scope,
                        () ->
                                service.pay(
                                        ready.order().orderId(),
                                        ready.order().version(),
                                        "first-pay",
                                        new PaymentInput("CASH", BigDecimal.ONE, null)));
        UUID id = first.order().orderId(), itemId = first.order().items().getFirst().orderItemId();
        assertThatThrownBy(
                        () ->
                                as(
                                        scope,
                                        () ->
                                                service.add(
                                                        id,
                                                        first.order().version(),
                                                        "blocked-add",
                                                        item())))
                .hasMessage("FINANCIAL_DATA_LOCKED_AFTER_PAYMENT");
        assertThatThrownBy(
                        () ->
                                as(
                                        scope,
                                        () ->
                                                service.remove(
                                                        id,
                                                        itemId,
                                                        first.order().version(),
                                                        "blocked-remove")))
                .hasMessage("FINANCIAL_DATA_LOCKED_AFTER_PAYMENT");
        assertThatThrownBy(
                        () ->
                                as(
                                        scope,
                                        () ->
                                                service.replace(
                                                        id,
                                                        itemId,
                                                        first.order().version(),
                                                        "blocked-replace",
                                                        item())))
                .hasMessage("FINANCIAL_DATA_LOCKED_AFTER_PAYMENT");
        assertThatThrownBy(
                        () ->
                                as(
                                        scope,
                                        () ->
                                                service.discard(
                                                        id,
                                                        first.order().version(),
                                                        "blocked-discard", "Duplicate")))
                .hasMessage("FINANCIAL_DATA_LOCKED_AFTER_PAYMENT");
        assertThatThrownBy(
                        () ->
                                as(
                                        scope,
                                        () ->
                                                service.cancelItem(
                                                        id,
                                                        itemId,
                                                        first.order().version(),
                                                        "blocked-cancel",
                                                        new CancelItemInput("test"))))
                .hasMessage("FINANCIAL_DATA_LOCKED_AFTER_PAYMENT");
        var other = create(UUID.randomUUID());
        assertThatThrownBy(
                        () ->
                                as(
                                        scope,
                                        () ->
                                                service.merge(
                                                        id,
                                                        first.order().version(),
                                                        "blocked-merge-source",
                                                        new MergeOrderInput(
                                                                other.order().orderId()))))
                .hasMessage("FINANCIAL_DATA_LOCKED_AFTER_PAYMENT");
        assertThatThrownBy(
                        () ->
                                as(
                                        scope,
                                        () ->
                                                service.merge(
                                                        other.order().orderId(),
                                                        other.order().version(),
                                                        "blocked-merge-target",
                                                        new MergeOrderInput(id))))
                .hasMessage("FINANCIAL_DATA_LOCKED_AFTER_PAYMENT");
        assertThatThrownBy(
                        () ->
                                as(
                                        scope,
                                        () ->
                                                service.split(
                                                        id,
                                                        first.order().version(),
                                                        "blocked-split",
                                                        new SplitOrderInput(
                                                                UUID.randomUUID(),
                                                                List.of(itemId),
                                                                null))))
                .hasMessage("FINANCIAL_DATA_LOCKED_AFTER_PAYMENT");
        var sent = send(first);
        var stored = as(scope, () -> repository.get(id));
        stored.order().progress(itemId, Order.Progress.IN_PROGRESS);
        stored.order().progress(itemId, Order.Progress.DONE);
        stored.order().progress(itemId, Order.Progress.SERVED);
        var progressed = as(scope, () -> repository.save(stored, sent.order().version()));
        assertThat(progressed.order().completed()).isTrue();
        var paid =
                as(
                        scope,
                        () ->
                                service.pay(
                                        id,
                                        progressed.version(),
                                        "last-pay",
                                        new PaymentInput(
                                                "CARD",
                                                progressed.order().balanceDue(),
                                                "external")));
        assertThat(paid.order().status()).isEqualTo(Order.Status.PAID);
    }
}
