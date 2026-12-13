package com.bf.cashflow.shift;

import com.bf.cashflow.cashbook.CashbookApi.Scope;
import com.bf.cashflow.shift.CounterService.Counter;
import com.bf.cashflow.shift.CounterService.Open;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class CounterStore {
    private final JdbcTemplate jdbc;
    private final ShiftPolicyStore policies;

    public CounterStore(JdbcTemplate jdbc, ShiftPolicyStore policies) {
        this.jdbc = jdbc;
        this.policies = policies;
    }

    record Row(UUID id, UUID actor, String status, BigDecimal amount, String note) {}

    Optional<Row> active(Scope scope, Counter pos) {
        policies.prepare(scope);
        return jdbc
                .query(
                        """
                        SELECT shift_id,opened_by,status,initial_balance,opening_note FROM cash_shifts
                        WHERE tenant_id=? AND branch_id=? AND device_id=? AND status<>'LOCKED'
                        """,
                        (rs, n) ->
                                new Row(
                                        rs.getObject(1, UUID.class),
                                        rs.getObject(2, UUID.class),
                                        rs.getString(3),
                                        rs.getBigDecimal(4),
                                        rs.getString(5)),
                        scope.tenant(),
                        scope.branch(),
                        pos.deviceId())
                .stream()
                .findFirst();
    }

    Optional<BigDecimal> previous(Scope scope, Counter pos) {
        return jdbc
                .query(
                        """
                        SELECT actual_cash_balance FROM cash_shifts
                        WHERE tenant_id=? AND branch_id=? AND device_id=? AND status='LOCKED'
                        ORDER BY closed_at DESC,shift_id LIMIT 1
                        """,
                        (rs, n) -> rs.getBigDecimal(1),
                        scope.tenant(),
                        scope.branch(),
                        pos.deviceId())
                .stream()
                .findFirst();
    }

    List<CounterService.Choice> choices(Scope scope, List<UUID> active) {
        policies.prepare(scope);
        return jdbc
                .query(
                        """
                        SELECT shift_id,counter_label,device_id FROM cash_shifts
                        WHERE tenant_id=? AND branch_id=? AND status='OPEN' AND device_id IS NOT NULL
                        ORDER BY counter_label,shift_id
                        """,
                        (rs, n) ->
                                active.contains(rs.getObject(3, UUID.class))
                                        ? new CounterService.Choice(
                                                rs.getObject(1, UUID.class), rs.getString(2))
                                        : null,
                        scope.tenant(),
                        scope.branch())
                .stream()
                .filter(choice -> choice != null)
                .toList();
    }

    boolean configured(Scope scope) {
        return policies.current(scope).isPresent();
    }

    Row reserve(Scope scope, Counter pos, Open request) {
        policies.prepare(scope);
        policies.lockBranch(scope);
        var active = active(scope, pos);
        var amount = new BigDecimal(request.amount());
        String note = request.note() == null ? "" : request.note().strip();
        if (active.isPresent()) {
            var row = active.get();
            if (!row.actor().equals(scope.actor())
                    || !row.id().equals(request.operationId())
                    || amount.compareTo(row.amount()) != 0
                    || !note.equals(row.note())) {
                throw CounterService.conflict("Quầy đã có ca chưa khóa.");
            }
            return row;
        }
        var policy =
                policies.current(scope)
                        .orElseThrow(() -> CounterService.conflict("Chưa có cấu hình ca."));
        var previous = previous(scope, pos).orElse(null);
        if (previous != null && previous.compareTo(amount) != 0 && note.isBlank()) {
            throw CounterService.conflict("Cần giải thích chênh lệch đầu ca.");
        }
        if (Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "SELECT EXISTS(SELECT 1 FROM cash_shifts WHERE tenant_id=? AND branch_id=?"
                                + " AND device_id IS NULL AND status='OPEN')",
                        Boolean.class,
                        scope.tenant(),
                        scope.branch()))) {
            throw CounterService.conflict("Cần chốt ca cũ của chi nhánh trước.");
        }
        try {
            jdbc.update(
                    """
                    INSERT INTO cash_shifts(shift_id,tenant_id,branch_id,opened_by,initial_balance,
                       status,device_id,counter_label,policy_revision,opening_note,suggested_cash)
                    VALUES (?,?,?,?,?,'OPENING',?,?,?,?,?)
                    """,
                    request.operationId(),
                    scope.tenant(),
                    scope.branch(),
                    scope.actor(),
                    amount,
                    pos.deviceId(),
                    pos.label(),
                    policy.policy().revision(),
                    note,
                    previous);
        } catch (DuplicateKeyException duplicate) {
            throw CounterService.conflict("Mã mở ca hoặc quầy đã được sử dụng.");
        }
        return new Row(request.operationId(), scope.actor(), "OPENING", amount, note);
    }

    void advance(Scope scope, Counter pos, UUID id, String from, String to) {
        policies.prepare(scope);
        int changed =
                jdbc.update(
                        """
                        UPDATE cash_shifts SET status=?,opened_at=CASE WHEN ?='OPEN' THEN clock_timestamp() ELSE opened_at END
                        WHERE tenant_id=? AND branch_id=? AND device_id=? AND shift_id=? AND opened_by=? AND status=?
                        """,
                        to,
                        to,
                        scope.tenant(),
                        scope.branch(),
                        pos.deviceId(),
                        id,
                        scope.actor(),
                        from);
        if (changed == 0
                && active(scope, pos)
                        .filter(
                                r ->
                                        r.id().equals(id)
                                                && r.actor().equals(scope.actor())
                                                && r.status().equals(to))
                        .isEmpty()) {
            throw CounterService.conflict("Trạng thái ca đã thay đổi.");
        }
    }
}
