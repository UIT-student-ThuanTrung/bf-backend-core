package com.bf.cashflow.shift;

import com.bf.cashflow.CashShiftStore;
import com.bf.cashflow.cashbook.CashbookApi.Scope;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

@Repository
public class ShiftPolicyStore {
    private final JdbcTemplate jdbc;
    private final CashShiftStore scopes;

    public ShiftPolicyStore(JdbcTemplate jdbc, CashShiftStore scopes) {
        this.jdbc = jdbc;
        this.scopes = scopes;
    }

    void prepare(Scope scope) {
        scopes.prepareScope(scope.tenant(), scope.branch());
    }

    /** Serialize policy changes and opening snapshots in the same branch only. */
    void lockBranch(Scope scope) {
        jdbc.queryForObject(
                "SELECT pg_advisory_xact_lock(hashtextextended(?,0))",
                Object.class,
                "shift-policy:" + scope.tenant() + ":" + scope.branch());
    }

    record Row(ShiftPolicy policy, UUID previous, UUID actor) {}

    private static Row row(ResultSet rs, int index) throws SQLException {
        return new Row(
                new ShiftPolicy(
                        rs.getObject("revision", UUID.class),
                        rs.getBoolean("blind"),
                        rs.getBigDecimal("threshold")),
                rs.getObject("previous_revision", UUID.class),
                rs.getObject("configured_by", UUID.class));
    }

    Optional<Row> find(Scope scope, UUID revision) {
        return jdbc
                .query(
                        "SELECT * FROM shift_policy_revisions WHERE tenant_id=? AND branch_id=? AND"
                                + " revision=?",
                        ShiftPolicyStore::row,
                        scope.tenant(),
                        scope.branch(),
                        revision)
                .stream()
                .findFirst();
    }

    Optional<Row> current(Scope scope) {
        return jdbc
                .query(
                        """
                        SELECT p.* FROM shift_policy_revisions p WHERE p.tenant_id=? AND p.branch_id=?
                        AND NOT EXISTS (SELECT 1 FROM shift_policy_revisions newer WHERE newer.tenant_id=p.tenant_id
                          AND newer.branch_id=p.branch_id AND newer.previous_revision=p.revision)
                        """,
                        ShiftPolicyStore::row,
                        scope.tenant(),
                        scope.branch())
                .stream()
                .findFirst();
    }

    void append(Scope scope, Row row) {
        jdbc.update(
                """
                INSERT INTO shift_policy_revisions
                (tenant_id,branch_id,revision,previous_revision,blind,threshold,configured_by)
                VALUES (?,?,?,?,?,?,?)
                """,
                scope.tenant(),
                scope.branch(),
                row.policy().revision(),
                row.previous(),
                row.policy().blind(),
                row.policy().threshold(),
                row.actor());
    }
}
