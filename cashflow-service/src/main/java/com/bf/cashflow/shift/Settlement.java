package com.bf.cashflow.shift;

import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import com.bf.cashflow.CashShiftService;
import com.bf.cashflow.cashbook.CashbookApi.Scope;
import com.bf.cashflow.shift.CounterService.Counter;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

@Service
public class Settlement {
    @Schema(name = "DrawerCount")
    public record Count(
            @NotNull UUID shiftId,
            @NotNull @Pattern(regexp = "^(0|[1-9][0-9]{0,13})$") String counted,
            @Size(max = 1000) String note) {}

    record Sales(
            UUID tenantId,
            UUID branchId,
            UUID shiftId,
            Long orders,
            Long cancelled,
            Long dineInOrders,
            Long takeawayOrders,
            BigDecimal cash,
            BigDecimal vietqr,
            BigDecimal card,
            BigDecimal other,
            BigDecimal discounts,
            BigDecimal refunds) {
        boolean matches(Scope scope, UUID shift) {
            return scope.tenant().equals(tenantId)
                    && scope.branch().equals(branchId)
                    && shift.equals(shiftId)
                    && orders != null
                    && cancelled != null
                    && orders >= cancelled
                    && cancelled >= 0
                    && ((dineInOrders == null && takeawayOrders == null)
                            || (dineInOrders != null
                                    && takeawayOrders != null
                                    && dineInOrders >= 0
                                    && takeawayOrders >= 0
                                    && orders - dineInOrders == takeawayOrders.longValue()))
                    && Stream.of(cash, vietqr, card, other, discounts, refunds)
                            .allMatch(
                                    n ->
                                            n != null
                                                    && n.signum() >= 0
                                                    && n.stripTrailingZeros().scale() <= 0);
        }
    }

    @Schema(name = "ShiftStatement")
    public record Statement(
            @NotNull UUID shiftId,
            @NotNull UUID deviceId,
            @NotNull String label,
            @NotNull UUID openedBy,
            @NotNull UUID closedBy,
            @NotNull Instant openedAt,
            @NotNull Instant countedAt,
            @NotNull String opening,
            @NotNull String income,
            @NotNull String expense,
            @NotNull String expected,
            @NotNull String counted,
            @NotNull String variance,
            String note,
            @NotNull Long orders,
            @NotNull Long cancelled,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long dineInOrders,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long takeawayOrders,
            @NotNull String cash,
            @NotNull String vietqr,
            @NotNull String card,
            @NotNull String other,
            @NotNull String discounts,
            @NotNull String refunds) {}

    @Schema(name = "CounterReport")
    public record Report(@NotNull String status, @NotNull Statement statement) {}

    private final CounterClient client;
    private final CashShiftService shifts;
    private final ShiftPolicyStore policies;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper json;

    public Settlement(
            CounterClient client,
            CashShiftService shifts,
            ShiftPolicyStore policies,
            JdbcTemplate jdbc,
            TransactionTemplate tx,
            JsonMapper json) {
        this.client = client;
        this.shifts = shifts;
        this.policies = policies;
        this.jdbc = jdbc;
        this.tx = tx;
        this.json = json;
    }

    List<Report> reports(Scope scope, Counter pos) {
        return tx.execute(
                ignored -> {
                    policies.prepare(scope);
                    return jdbc.query(
                            """
                            SELECT status,close_record FROM cash_shifts
                            WHERE tenant_id=? AND branch_id=? AND device_id=? AND opened_by=? AND close_record IS NOT NULL
                            ORDER BY closed_at DESC
                            """,
                            (rs, n) ->
                                    new Report(
                                            rs.getString(1),
                                            json.readValue(rs.getString(2), Statement.class)),
                            scope.tenant(),
                            scope.branch(),
                            pos.deviceId(),
                            scope.actor());
                });
    }

    @Schema(name = "CounterClosingPreview")
    public record Preview(
            @NotNull UUID shiftId,
            @NotNull Boolean blind,
            @Schema(types = {"string", "null"}) String expectedCash) {}

    Preview preview(Scope scope, Counter pos) {
        var state =
                Objects.requireNonNull(
                        tx.execute(
                                ignored -> {
                                    policies.prepare(scope);
                                    return jdbc
                                            .query(
                                                    """
                                                    SELECT s.shift_id,p.blind FROM cash_shifts s JOIN shift_policy_revisions p
                                                      ON p.tenant_id=s.tenant_id AND p.branch_id=s.branch_id
                                                        AND p.revision=s.policy_revision
                                                    WHERE s.tenant_id=? AND s.branch_id=? AND s.device_id=? AND s.opened_by=?
                                                      AND s.status='OPEN'
                                                    """,
                                                    (rs, n) ->
                                                            new Preview(
                                                                    rs.getObject(1, UUID.class),
                                                                    rs.getBoolean(2),
                                                                    null),
                                                    scope.tenant(),
                                                    scope.branch(),
                                                    pos.deviceId(),
                                                    scope.actor())
                                            .stream()
                                            .findFirst()
                                            .orElseThrow(
                                                    () ->
                                                            CounterService.conflict(
                                                                    "Chưa có ca mở tại quầy này."));
                                }));
        client.summary(scope, state.shiftId(), true);
        if (state.blind()) {
            return state;
        }
        return tx.execute(
                ignored -> {
                    var totals =
                            shifts.lockedTotals(scope.tenant(), scope.branch(), state.shiftId());
                    var expected = totals.opening().add(totals.income()).subtract(totals.expense());
                    return new Preview(state.shiftId(), false, expected.toPlainString());
                });
    }

    private record Row(String status, Instant opened, ShiftPolicy policy, String record) {}

    private Report submit(Scope scope, Counter pos, Count request, Sales sales, UUID opener) {
        policies.prepare(scope);
        var row =
                jdbc
                        .query(
                                """
                                SELECT s.status,s.opened_at,p.revision,p.blind,p.threshold,s.close_record
                                FROM cash_shifts s JOIN shift_policy_revisions p ON p.tenant_id=s.tenant_id
                                  AND p.branch_id=s.branch_id AND p.revision=s.policy_revision
                                WHERE s.tenant_id=? AND s.branch_id=? AND s.device_id=? AND s.shift_id=? AND s.opened_by=?
                                FOR UPDATE OF s
                                """,
                                (rs, n) ->
                                        new Row(
                                                rs.getString(1),
                                                rs.getTimestamp(2).toInstant(),
                                                new ShiftPolicy(
                                                        rs.getObject(3, UUID.class),
                                                        rs.getBoolean(4),
                                                        rs.getBigDecimal(5)),
                                                rs.getString(6)),
                                scope.tenant(),
                                scope.branch(),
                                pos.deviceId(),
                                request.shiftId(),
                                opener)
                        .stream()
                        .findFirst()
                        .orElseThrow(
                                () -> CounterService.conflict("Ca không thuộc phiên quầy này."));
        String note =
                request.note() == null || request.note().isBlank() ? null : request.note().strip();
        if (row.record() != null) {
            var stored = json.readValue(row.record(), Statement.class);
            if (!scope.actor().equals(stored.closedBy())
                    || !stored.counted().equals(request.counted())
                    || !Objects.equals(stored.note(), note)) {
                throw CounterService.conflict("Không được sửa biên bản đã lập.");
            }
            return new Report(row.status(), stored);
        }
        if (!"OPEN".equals(row.status())) {
            throw CounterService.conflict("Ca chưa mở.");
        }
        var totals = shifts.lockedTotals(scope.tenant(), scope.branch(), request.shiftId());
        var count =
                row.policy()
                        .reconcile(
                                totals.opening(),
                                totals.income(),
                                totals.expense(),
                                new BigDecimal(request.counted()));
        if (count.reviewRequired() && note == null) {
            throw CounterService.conflict("Chênh lệch vượt ngưỡng. Cần giải trình.");
        }
        if (sales == null) {
            return null;
        }
        var statement =
                new Statement(
                        request.shiftId(),
                        pos.deviceId(),
                        pos.label(),
                        opener,
                        scope.actor(),
                        row.opened(),
                        Instant.now(),
                        totals.opening().toPlainString(),
                        totals.income().toPlainString(),
                        totals.expense().toPlainString(),
                        count.expected().toPlainString(),
                        request.counted(),
                        count.variance().toPlainString(),
                        note,
                        sales.orders(),
                        sales.cancelled(),
                        sales.dineInOrders(),
                        sales.takeawayOrders(),
                        sales.cash().toPlainString(),
                        sales.vietqr().toPlainString(),
                        sales.card().toPlainString(),
                        sales.other().toPlainString(),
                        sales.discounts().toPlainString(),
                        sales.refunds().toPlainString());
        String status = count.reviewRequired() ? "VARIANCE_REVIEW" : "CLOSED";
        if (jdbc.update(
                        """
                        UPDATE cash_shifts SET status=?,closed_at=clock_timestamp(),closed_by=?,actual_cash_balance=?,close_record=?::jsonb
                        WHERE tenant_id=? AND branch_id=? AND shift_id=? AND status='OPEN' AND close_record IS NULL
                        """,
                        status,
                        scope.actor(),
                        count.counted(),
                        json.writeValueAsString(statement),
                        scope.tenant(),
                        scope.branch(),
                        request.shiftId())
                != 1) {
            throw CounterService.conflict("Ca đã thay đổi.");
        }
        return new Report(status, statement);
    }

    Report close(Scope scope, Counter pos, Count request) {
        return close(scope, pos, request, scope.actor());
    }

    private Report close(Scope scope, Counter pos, Count request, UUID opener) {
        var result = tx.execute(ignored -> submit(scope, pos, request, null, opener));
        if (result == null) {
            var sales = client.seal(scope, request.shiftId());
            client.transition(scope, pos, request.shiftId(), "FROZEN");
            result =
                    Objects.requireNonNull(
                            tx.execute(ignored -> submit(scope, pos, request, sales, opener)));
        }
        return finish(scope, pos, request.shiftId(), result);
    }

    @Schema(name = "ShiftIntervention")
    public record Intervention(
            @NotNull UUID shiftId,
            @NotNull @Pattern(regexp = "^[0-9]{4}$") String pin,
            @NotBlank @Size(max = 1000) String reason,
            @Pattern(regexp = "^(0|[1-9][0-9]{0,13})$") String counted) {
        @Override
        public String toString() {
            return "Shift intervention";
        }
    }

    @Schema(name = "BranchShift")
    public record BranchShift(
            @NotNull UUID shiftId,
            @NotNull UUID deviceId,
            @NotNull String label,
            @NotNull UUID openedBy,
            @NotNull Instant openedAt,
            @NotNull String status,
            Statement statement,
            UUID approvedBy,
            Instant approvedAt,
            String approvalReason) {}

    public List<BranchShift> list(Scope scope) {
        return query(scope, null);
    }

    private List<BranchShift> query(Scope scope, UUID id) {
        return tx.execute(
                ignored -> {
                    policies.prepare(scope);
                    return jdbc.query(
                            """
                            SELECT shift_id,device_id,counter_label,opened_by,opened_at,status,close_record,
                                   approved_by,approved_at,approval_reason FROM cash_shifts
                            WHERE tenant_id=? AND branch_id=? AND device_id IS NOT NULL
                              AND status IN ('OPEN','CLOSED','VARIANCE_REVIEW','LOCKED')
                              AND (?::uuid IS NULL OR shift_id=?)
                            ORDER BY (status='VARIANCE_REVIEW') DESC, (status='LOCKED'),opened_at DESC
                            """,
                            (rs, n) ->
                                    new BranchShift(
                                            rs.getObject(1, UUID.class),
                                            rs.getObject(2, UUID.class),
                                            rs.getString(3),
                                            rs.getObject(4, UUID.class),
                                            rs.getTimestamp(5).toInstant(),
                                            rs.getString(6),
                                            rs.getString(7) == null
                                                    ? null
                                                    : json.readValue(
                                                            rs.getString(7), Statement.class),
                                            rs.getObject(8, UUID.class),
                                            rs.getTimestamp(9) == null
                                                    ? null
                                                    : rs.getTimestamp(9).toInstant(),
                                            rs.getString(10)),
                            scope.tenant(),
                            scope.branch(),
                            id,
                            id);
                });
    }

    public Report intervene(
            Scope scope, String authorization, Intervention input, boolean approval) {
        var row =
                query(scope, input.shiftId()).stream()
                        .findFirst()
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "Shift inaccessible"));
        var pos =
                new Counter(
                        scope.tenant(),
                        scope.branch(),
                        row.deviceId(),
                        row.label(),
                        "POS",
                        "ORIGINAL");
        var reason = input.reason().strip();
        if (!approval) {
            if (input.counted() == null || row.openedBy().equals(scope.actor())) {
                throw CounterService.conflict("Cần số đếm của ca chốt thay.");
            }
            client.authorize(scope, authorization, row.shiftId(), null, input.pin(), reason);
            return close(
                    scope, pos, new Count(row.shiftId(), input.counted(), reason), row.openedBy());
        }
        if (input.counted() != null
                || row.statement() == null
                || row.statement().closedBy().equals(scope.actor())) {
            throw CounterService.conflict(
                    "Người duyệt phải khác người chốt. Không nhập lại số đếm.");
        }
        if (scope.actor().equals(row.approvedBy()) && reason.equals(row.approvalReason())) {
            return finish(scope, pos, row.shiftId(), new Report(row.status(), row.statement()));
        }
        if (!"VARIANCE_REVIEW".equals(row.status())) {
            throw CounterService.conflict("Ca không chờ duyệt.");
        }
        client.authorize(
                scope,
                authorization,
                row.shiftId(),
                row.statement().closedBy(),
                input.pin(),
                reason);
        tx.executeWithoutResult(
                ignored -> {
                    policies.prepare(scope);
                    if (jdbc.update(
                                    """
                                    UPDATE cash_shifts SET status='CLOSED',approved_by=?,approved_at=clock_timestamp(),approval_reason=?
                                    WHERE tenant_id=? AND branch_id=? AND shift_id=? AND status='VARIANCE_REVIEW'
                                      AND closed_by=? AND closed_by<>? AND approved_by IS NULL
                                    """,
                                    scope.actor(),
                                    reason,
                                    scope.tenant(),
                                    scope.branch(),
                                    row.shiftId(),
                                    row.statement().closedBy(),
                                    scope.actor())
                            != 1) {
                        throw CounterService.conflict("Ca đã được xử lý.");
                    }
                });
        return finish(scope, pos, row.shiftId(), new Report("CLOSED", row.statement()));
    }

    private Report finish(Scope scope, Counter pos, UUID id, Report result) {
        if (!"CLOSED".equals(result.status())) {
            return result;
        }
        client.transition(scope, pos, id, "LOCKED");
        tx.executeWithoutResult(
                ignored -> {
                    policies.prepare(scope);
                    jdbc.update(
                            """
                            UPDATE cash_shifts SET status='LOCKED'
                            WHERE tenant_id=? AND branch_id=? AND shift_id=? AND status='CLOSED' AND close_record IS NOT NULL
                            """,
                            scope.tenant(),
                            scope.branch(),
                            id);
                });
        return new Report("LOCKED", result.statement());
    }
}
