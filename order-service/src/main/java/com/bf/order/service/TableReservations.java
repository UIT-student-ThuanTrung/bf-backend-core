package com.bf.order.service;

import com.bf.order.context.OrderJobExecutor;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.OrderFailure;
import com.bf.order.integration.OrderDependencies;
import com.bf.order.persistence.OrderTransactionExecutor;
import com.bf.order.security.OrderScope;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class TableReservations {
    public record ReservationWindow(@Positive int beforeMinutes, @Positive int afterMinutes) {}

    public record ReserveTable(
            @NotNull UUID reservationId,
            @NotNull UUID tableId,
            @NotNull Instant appointment,
            @Positive int guests,
            @NotBlank @Size(max = 120) String guestName,
            @NotBlank @Size(max = 32) String phone) {}

    public record HeldTable(
            UUID reservationId,
            UUID tableId,
            Instant appointment,
            Instant startsAt,
            Instant endsAt,
            int guests,
            boolean holding,
            boolean occupied) {}

    public record ReservationDetail(HeldTable hold, String guestName, String phone) {}

    private final OrderTransactionExecutor transactions;
    private final OrderDependencies dependencies;
    private final OrderJobExecutor jobs;
    private final OrderContactAuthorities cleanup;

    public TableReservations(
            OrderTransactionExecutor transactions,
            OrderDependencies dependencies,
            OrderJobExecutor jobs,
            OrderContactAuthorities cleanup) {
        this.transactions = transactions;
        this.dependencies = dependencies;
        this.jobs = jobs;
        this.cleanup = cleanup;
    }

    private static OrderScope check(boolean admin) {
        var scope = OrderScopeContext.require();
        boolean allowed =
                admin
                        ? scope.role() == OrderScope.Role.OWNER
                                || scope.role() == OrderScope.Role.MANAGER
                        : scope.role() == OrderScope.Role.CASHIER
                                || scope.role() == OrderScope.Role.WAITER;
        if (!allowed) {
            throw new OrderFailure(403, "FORBIDDEN");
        }
        return scope;
    }

    public ReservationWindow configure(ReservationWindow input) {
        var scope = check(true);
        return transactions.write(
                sql -> {
                    sql.update(
                            """
                            INSERT INTO reservation_windows(tenant_id,branch_id,before_minutes,after_minutes,changed_by)
                            VALUES (?,?,?,?,?) ON CONFLICT (tenant_id,branch_id) DO UPDATE SET
                            before_minutes=excluded.before_minutes, after_minutes=excluded.after_minutes,
                            changed_by=excluded.changed_by
                            """,
                            scope.tenantId(),
                            scope.branchId(),
                            input.beforeMinutes(),
                            input.afterMinutes(),
                            scope.userId());
                    return input;
                });
    }

    private static ReservationWindow window(JdbcOperations sql) {
        return sql
                .query(
                        "SELECT before_minutes,after_minutes FROM reservation_windows",
                        (r, n) -> new ReservationWindow(r.getInt(1), r.getInt(2)))
                .stream()
                .findFirst()
                .orElseThrow(() -> OrderFailure.conflict("RESERVATION_WINDOW_REQUIRED"));
    }

    public ReservationWindow settings() {
        check(true);
        return transactions.read(TableReservations::window);
    }

    private static void lock(JdbcOperations sql, UUID table) {
        var scope = OrderScopeContext.require();
        sql.queryForObject(
                "SELECT pg_advisory_xact_lock(hashtextextended(?,1))",
                Object.class,
                scope.tenantId() + ":" + scope.branchId() + ":" + table);
    }

    // Same lock for booking, opening and moving into a vacant table. Half-open intervals.
    static void claim(JdbcOperations sql, UUID table, UUID reservation) {
        if (table == null) {
            if (reservation != null) {
                throw new OrderFailure(400, "INVALID_RESERVATION");
            }
            return;
        }
        lock(sql, table);
        var active =
                sql.query(
                        """
                        SELECT reservation_id FROM table_reservations WHERE table_id=? AND state='HELD'
                          AND starts_at<=statement_timestamp() AND ends_at>statement_timestamp() FOR UPDATE
                        """,
                        (r, n) -> r.getObject(1, UUID.class),
                        table);
        if (reservation == null) {
            if (!active.isEmpty()) {
                throw OrderFailure.conflict("TABLE_RESERVED");
            }
            return;
        }
        check(false);
        if (!active.equals(List.of(reservation))) {
            throw OrderFailure.conflict("RESERVATION_NOT_ACTIVE");
        }
        finish(sql, reservation, "ARRIVED");
    }

    private static void finish(JdbcOperations sql, UUID id, String state) {
        int changed =
                sql.update(
                        """
                        UPDATE table_reservations SET state=?,guest_name=NULL,phone=NULL
                        WHERE reservation_id=? AND state='HELD' AND ends_at>statement_timestamp()
                        """,
                        state,
                        id);
        if (changed != 1) {
            if (!Boolean.TRUE.equals(sql.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM table_reservations WHERE reservation_id=?)",
                    Boolean.class, id))) {
                throw new OrderFailure(404, "RESERVATION_NOT_FOUND");
            }
            throw OrderFailure.conflict("RESERVATION_NOT_ACTIVE");
        }
    }

    public void cancel(UUID id) {
        check(false);
        transactions.write(
                sql -> {
                    finish(sql, id, "CANCELLED");
                    return null;
                });
    }

    public HeldTable reserve(ReserveTable input) {
        var scope = check(false);
        cleanup.requireBranch();
        dependencies.transferTableName(input.tableId(), false);
        return transactions.write(
                sql -> {
                    lock(sql, input.tableId());
                    var existing = find(sql, input.reservationId());
                    if (!existing.isEmpty()) {
                        var prior = existing.getFirst();
                        if (!prior.hold().tableId().equals(input.tableId())
                                || prior.hold().guests() != input.guests()
                                || !prior.hold().appointment().equals(input.appointment())
                                || !prior.phone().equals(input.phone().trim())
                                || !prior.guestName().equals(input.guestName().trim())) {
                            throw OrderFailure.conflict("RESERVATION_ID_REUSED");
                        }
                        return prior.hold();
                    }
                    var policy = window(sql);
                    var time = input.appointment();
                    if (!time.isAfter(Instant.now()) || time.getNano() % 1000 != 0) {
                        throw new OrderFailure(400, "INVALID_APPOINTMENT");
                    }
                    var start = Timestamp.from(time.minusSeconds(60L * policy.beforeMinutes()));
                    var end = Timestamp.from(time.plusSeconds(60L * policy.afterMinutes()));
                    if (Boolean.TRUE.equals(
                            sql.queryForObject(
                                    """
                                    SELECT EXISTS (SELECT 1 FROM table_reservations WHERE table_id=? AND state='HELD'
                                      AND ends_at>statement_timestamp() AND starts_at<? AND ends_at>?)
                                    """,
                                    Boolean.class,
                                    input.tableId(),
                                    end,
                                    start))) {
                        throw OrderFailure.conflict("RESERVATION_OVERLAP");
                    }
                    int rows =
                            sql.update(
                                    """
                                    INSERT INTO table_reservations(tenant_id,branch_id,reservation_id,table_id,appointment,
                                      starts_at,ends_at,guests,guest_name,phone,created_by,state)
                                    VALUES (?,?,?,?,?,?,?,?,?,?,?,'HELD') ON CONFLICT DO NOTHING
                                    """,
                                    scope.tenantId(),
                                    scope.branchId(),
                                    input.reservationId(),
                                    input.tableId(),
                                    Timestamp.from(time),
                                    start,
                                    end,
                                    input.guests(),
                                    input.guestName().trim(),
                                    input.phone().trim(),
                                    scope.userId());
                    if (rows != 1) {
                        throw OrderFailure.conflict("RESERVATION_ID_REUSED");
                    }
                    return find(sql, input.reservationId()).getFirst().hold();
                });
    }

    private static final String PROJECTION =
            """
            SELECT r.reservation_id,r.table_id,r.appointment,r.starts_at,r.ends_at,r.guests,
              r.starts_at<=statement_timestamp() AS holding,
              EXISTS(SELECT 1 FROM orders o WHERE o.table_id=r.table_id AND o.holds_table) AS occupied
            """;
    private static final String LIVE =
            """
             FROM table_reservations r WHERE r.state='HELD' AND r.ends_at>statement_timestamp()
            """;

    private static HeldTable row(ResultSet r) throws SQLException {
        return new HeldTable(
                r.getObject(1, UUID.class),
                r.getObject(2, UUID.class),
                r.getTimestamp(3).toInstant(),
                r.getTimestamp(4).toInstant(),
                r.getTimestamp(5).toInstant(),
                r.getInt(6),
                r.getBoolean(7),
                r.getBoolean(8));
    }

    private static List<ReservationDetail> find(JdbcOperations sql, UUID id) {
        return sql.query(
                PROJECTION + ",r.guest_name,r.phone " + LIVE + " AND r.reservation_id=?",
                (r, n) -> new ReservationDetail(row(r), r.getString(9), r.getString(10)),
                id);
    }

    public List<HeldTable> list() {
        check(false);
        return transactions.read(
                sql -> sql.query(PROJECTION + LIVE + " ORDER BY r.appointment", (r, n) -> row(r)));
    }

    public ReservationDetail detail(UUID id) {
        check(false);
        return transactions.read(
                sql ->
                        find(sql, id).stream()
                                .findFirst()
                                .orElseThrow(() -> new OrderFailure(404, "RESERVATION_NOT_FOUND")));
    }

    @Scheduled(fixedDelayString = "${order.contact-cleanup.poll-ms:60000}")
    public void expire() {
        for (var scope : cleanup.scopes()) {
            jobs.execute(
                    scope,
                    () ->
                            transactions.write(
                                    sql ->
                                            sql.update(
                                                    """
                                                    UPDATE table_reservations SET state='EXPIRED',guest_name=NULL,phone=NULL
                                                    WHERE state='HELD' AND ends_at<=statement_timestamp()
                                                    """)));
        }
    }
}
