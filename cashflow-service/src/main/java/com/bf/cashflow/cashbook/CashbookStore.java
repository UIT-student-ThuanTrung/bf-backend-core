package com.bf.cashflow.cashbook;

import com.bf.cashflow.CashShiftStore;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Persistence only; all statements execute in the service's RLS-scoped transaction. */
@Repository
public class CashbookStore {
    private static final String COLUMNS =
            """
            e.entry_id,e.source_id,e.source_type,e.fund,e.direction,e.amount,e.category,e.note,
            e.shift_id,e.created_by,e.created_at,
            EXISTS(SELECT 1 FROM cashbook_attachments a WHERE a.entry_id=e.entry_id) AS image
            """;
    private final JdbcTemplate jdbc;
    private final CashShiftStore scopes;

    public CashbookStore(JdbcTemplate jdbc, CashShiftStore scopes) {
        this.jdbc = jdbc;
        this.scopes = scopes;
    }

    public void prepare(CashbookApi.Scope scope) {
        scopes.prepareScope(scope.tenant(), scope.branch());
    }

    public void lockOperation(CashbookApi.Scope scope, CashbookApi.Manual request) {
        jdbc.queryForObject(
                "SELECT pg_advisory_xact_lock(hashtextextended(?,0))",
                Object.class,
                "manual-cashbook:" + scope.tenant() + ":" + request.operationId());
    }

    public record Prior(long id, boolean matches) {}

    public Optional<Prior> prior(CashbookApi.Scope scope, CashbookApi.Manual request, String hash) {
        var rows =
                jdbc.query(
                        "SELECT entry_id, branch_id=? AND created_by=? AND content_hash=? AS"
                                + " matches FROM cashbook_entries WHERE tenant_id=? AND"
                                + " source_type='MANUAL' AND source_id=?",
                        (r, n) -> new Prior(r.getLong(1), r.getBoolean(2)),
                        scope.branch(),
                        scope.actor(),
                        hash,
                        scope.tenant(),
                        request.operationId());
        return rows.stream().findFirst();
    }

    public Optional<CashbookApi.ReversalStatus> reversalStatus(CashbookApi.Scope scope, long id) {
        return jdbc
                .query(
                        """
                        SELECT e.source_type='MANUAL' AND s.status='LOCKED' AND r.entry_id IS NULL,
                               e.original_entry_id,r.entry_id
                        FROM cashbook_entries e
                        LEFT JOIN cash_shifts s ON s.tenant_id=e.tenant_id AND s.branch_id=e.branch_id AND s.shift_id=e.shift_id
                        LEFT JOIN cashbook_entries r ON r.tenant_id=e.tenant_id AND r.branch_id=e.branch_id
                          AND r.original_entry_id=e.entry_id
                        WHERE e.tenant_id=? AND e.branch_id=? AND e.entry_id=?
                        """,
                        (rs, n) ->
                                new CashbookApi.ReversalStatus(
                                        rs.getBoolean(1), rs.getString(2), rs.getString(3)),
                        scope.tenant(),
                        scope.branch(),
                        id)
                .stream()
                .findFirst();
    }

    public void lockReversal(CashbookApi.Scope scope, long id) {
        jdbc.queryForObject(
                "SELECT pg_advisory_xact_lock(hashtextextended(?,0))",
                Object.class,
                "reverse:" + scope.tenant() + ":" + scope.branch() + ":" + id);
    }

    public long reverse(CashbookApi.Scope scope, long original, CashbookApi.Reversal input) {
        var id =
                jdbc.queryForObject(
                        """
                        INSERT INTO cashbook_entries(tenant_id,branch_id,source_type,source_id,event_id,fund,
                            direction,amount,category,note,shift_id,created_by,original_entry_id)
                        SELECT tenant_id,branch_id,'MANUAL_REVERSAL',?,?,fund,
                            CASE WHEN direction='IN' THEN 'OUT' ELSE 'IN' END,amount,category,?,?,?,entry_id
                        FROM cashbook_entries WHERE tenant_id=? AND branch_id=? AND entry_id=? AND source_type='MANUAL'
                        RETURNING entry_id
                        """,
                        Long.class,
                        input.operationId(),
                        input.operationId(),
                        input.reason().strip(),
                        input.shiftId(),
                        scope.actor(),
                        scope.tenant(),
                        scope.branch(),
                        original);
        if (id == null) {
            throw new IllegalStateException("Missing reversal");
        }
        return id;
    }

    public List<UUID> openShiftIds(CashbookApi.Scope scope) {
        return jdbc.query(
                "SELECT shift_id FROM cash_shifts WHERE tenant_id=? AND branch_id=?"
                        + " AND status='OPEN' ORDER BY shift_id FOR UPDATE",
                (r, n) -> r.getObject(1, UUID.class),
                scope.tenant(),
                scope.branch());
    }

    public long insert(CashbookApi.Scope scope, CashbookApi.Manual request, String hash) {
        Long id =
                jdbc.queryForObject(
                        """
                        INSERT INTO cashbook_entries(tenant_id,branch_id,source_type,source_id,event_id,fund,
                            direction,amount,category,note,shift_id,created_by,content_hash)
                        VALUES(?,?,'MANUAL',?,?,?,?,?,?,?,?,?,?) RETURNING entry_id
                        """,
                        Long.class,
                        scope.tenant(),
                        scope.branch(),
                        request.operationId(),
                        request.operationId(),
                        request.fund(),
                        request.direction(),
                        request.amount(),
                        request.category().strip(),
                        request.note() == null ? null : request.note().strip(),
                        request.shiftId(),
                        scope.actor(),
                        hash);
        if (id == null) {
            throw new IllegalStateException("Manual cashbook insert returned no identity");
        }
        if (request.attachment() != null) {
            jdbc.update(
                    "INSERT INTO"
                        + " cashbook_attachments(entry_id,tenant_id,branch_id,content_type,content)"
                        + " VALUES(?,?,?,?,?)",
                    id,
                    scope.tenant(),
                    scope.branch(),
                    request.attachment().contentType(),
                    request.attachment().content());
        }
        return id;
    }

    public Optional<CashbookApi.Entry> entry(CashbookApi.Scope scope, long id) {
        return jdbc
                .query(
                        "SELECT "
                                + COLUMNS
                                + " FROM cashbook_entries e"
                                + " WHERE e.tenant_id=? AND e.branch_id=? AND e.entry_id=?",
                        CashbookStore::map,
                        scope.tenant(),
                        scope.branch(),
                        id)
                .stream()
                .findFirst();
    }

    public Optional<CashbookApi.Image> image(CashbookApi.Scope scope, long id) {
        return jdbc
                .query(
                        "SELECT content_type,content FROM cashbook_attachments"
                                + " WHERE tenant_id=? AND branch_id=? AND entry_id=?",
                        (r, n) -> new CashbookApi.Image(r.getString(1), r.getBytes(2)),
                        scope.tenant(),
                        scope.branch(),
                        id)
                .stream()
                .findFirst();
    }

    public CashbookApi.Page page(CashbookApi.Scope scope, CashbookApi.Filter filter) {
        String where =
                " WHERE e.tenant_id=? AND e.branch_id=? AND (?::varchar IS NULL OR e.fund=?)"
                        + " AND (?::varchar IS NULL OR COALESCE(e.category,e.source_type)=?)"
                        + " AND (?::timestamptz IS NULL OR e.created_at>=?::timestamptz)"
                        + " AND (?::timestamptz IS NULL OR e.created_at<?::timestamptz)";
        Object[] args = {
            scope.tenant(),
            scope.branch(),
            filter.fund(),
            filter.fund(),
            filter.category(),
            filter.category(),
            timestamp(filter.from()),
            timestamp(filter.from()),
            timestamp(filter.until()),
            timestamp(filter.until())
        };
        var all = new ArrayList<Object>(Arrays.asList(args));
        all.add(filter.size());
        all.add((long) filter.page() * filter.size());
        var rows =
                jdbc.query(
                        "SELECT "
                                + COLUMNS
                                + " FROM cashbook_entries e"
                                + where
                                + " ORDER BY e.created_at DESC,e.entry_id DESC LIMIT ? OFFSET ?",
                        CashbookStore::map,
                        all.toArray());
        Long count =
                jdbc.queryForObject(
                        "SELECT count(*) FROM cashbook_entries e" + where, Long.class, args);
        return new CashbookApi.Page(
                rows,
                count == null ? 0 : count,
                filter.page(),
                filter.size(),
                balances(scope, null),
                filter.from() == null
                        ? new CashbookApi.Balances(BigDecimal.ZERO, BigDecimal.ZERO)
                        : balances(scope, filter.from()),
                balances(scope, filter.until()));
    }

    private CashbookApi.Balances balances(CashbookApi.Scope scope, Instant before) {
        return jdbc.queryForObject(
                """
                SELECT COALESCE(sum(CASE WHEN fund='CASH' THEN CASE WHEN direction='IN' THEN amount ELSE -amount END ELSE 0 END),0),
                       COALESCE(sum(CASE WHEN fund='BANK' THEN CASE WHEN direction='IN' THEN amount ELSE -amount END ELSE 0 END),0)
                FROM cashbook_entries WHERE tenant_id=? AND branch_id=?
                AND (?::timestamptz IS NULL OR created_at<?::timestamptz)
                """,
                (r, n) -> new CashbookApi.Balances(r.getBigDecimal(1), r.getBigDecimal(2)),
                scope.tenant(),
                scope.branch(),
                timestamp(before),
                timestamp(before));
    }

    public List<String> categories(CashbookApi.Scope scope) {
        return jdbc.query(
                "SELECT DISTINCT COALESCE(category,source_type) FROM cashbook_entries"
                        + " WHERE tenant_id=? AND branch_id=? ORDER BY 1",
                (r, n) -> r.getString(1),
                scope.tenant(),
                scope.branch());
    }

    private static Timestamp timestamp(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    private static CashbookApi.Entry map(ResultSet r, int n) throws SQLException {
        return new CashbookApi.Entry(
                r.getLong("entry_id"),
                r.getObject("source_id", UUID.class),
                r.getString("source_type"),
                r.getString("fund"),
                r.getString("direction"),
                r.getBigDecimal("amount"),
                r.getString("category"),
                r.getString("note"),
                r.getObject("shift_id", UUID.class),
                r.getObject("created_by", UUID.class),
                r.getTimestamp("created_at").toInstant(),
                r.getBoolean("image"),
                false);
    }
}
