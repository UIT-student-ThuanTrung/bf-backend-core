package com.bf.auth.service;

import com.bf.auth.exception.RevocationOperationException;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCallback;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.RowMapperResultSetExtractor;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Repository
public class AccessRevocationStore {
    private final JdbcTemplate jdbc;

    public AccessRevocationStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Snapshot(Instant now, long userRevision, Long tenantRevision) {}

    public record State(
            Instant now,
            Long userRevision,
            String userStatus,
            Long tenantRevision,
            String tenantStatus,
            boolean revoked,
            UUID sessionAdmin,
            UUID sessionTenant,
            Instant sessionExpiry,
            Instant sessionRevoked,
            boolean rolePermitted) {}

    public void boundNetworkDeadline(long started, long budgetMillis) {
        long remaining = budgetMillis - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        if (remaining <= 0) {
            throw new RevocationOperationException(503);
        }
        try {
            DataSourceUtils.getConnection(jdbc.getDataSource())
                    .setNetworkTimeout(Runnable::run, (int) Math.min(400, remaining));
        } catch (SQLException unavailable) {
            throw new RevocationOperationException(503);
        }
    }

    public Instant now() {
        try {
            return jdbc.queryForObject("select clock_timestamp()", Timestamp.class).toInstant();
        } catch (DataAccessException unavailable) {
            throw new RevocationOperationException(503);
        }
    }

    public void subject(UUID actor) {
        AuthSqlScope.bind(jdbc, "bf.auth_subject", actor);
    }

    public void ownerDirectory() {
        AuthSqlScope.bind(jdbc, "bf.owner_directory", "summary");
    }

    public void tenantScope(UUID tenant) {
        AuthSqlScope.bind(jdbc, "app.tenant_id", tenant);
    }

    private void revisionScope(UUID tenant) {
        jdbc.queryForObject("SELECT set_config('bf.revision_tenant',?,true)",
                String.class, tenant == null ? "" : tenant.toString());
    }

    public void supportScope(UUID tenant, UUID session) {
        jdbc.queryForObject("SELECT set_config('bf.support_tenant',?,true)",
                String.class, tenant == null ? "" : tenant.toString());
        jdbc.queryForObject("SELECT set_config('bf.support_session',?,true)",
                String.class, session == null ? "" : session.toString());
    }

    public Snapshot issuance(UUID user, UUID tenant) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                && jdbc.getDataSource() != null) {
            var tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
            return tx.execute(status -> issuanceInTransaction(user, tenant));
        }
        return issuanceInTransaction(user, tenant);
    }

    private Snapshot issuanceInTransaction(UUID user, UUID tenant) {
        try {
            subject(user);
            revisionScope(tenant);
            var rows =
                    jdbc.query(
                            """
                            select clock_timestamp(),s.revision,ts.revision,u.status,t.status
                            from users u left join auth_access_user_state s on s.user_id=u.id
                            left join tenants t on t.id=? left join auth_access_tenant_state ts on ts.tenant_id=t.id
                            where u.id=?
                            """,
                            (rs, n) -> {
                                Long revision = rs.getObject(2, Long.class),
                                        tenantRevision = rs.getObject(3, Long.class);
                                if (revision == null
                                        || (tenant != null && tenantRevision == null)) {
                                    throw new RevocationOperationException(503);
                                }
                                if (!"ACTIVE".equals(rs.getString(4))
                                        || (tenant != null && !"ACTIVE".equals(rs.getString(5)))) {
                                    throw new RevocationOperationException(403);
                                }
                                return new Snapshot(
                                        rs.getTimestamp(1).toInstant(), revision, tenantRevision);
                            },
                            tenant,
                            user);
            if (rows.isEmpty()) {
                throw new RevocationOperationException(401);
            }
            return rows.getFirst();
        } catch (DataAccessException unavailable) {
            throw new RevocationOperationException(503);
        }
    }

    // pgJDBC sends both statements in one exchange. Keep separate statements so
    // PostgreSQL finishes setting the transaction-local scope before any RLS scan.
    private <T> List<T> scopedRead(String sql, RowMapper<T> mapper, Object... params) {
        return jdbc.execute(sql, (PreparedStatementCallback<List<T>>) statement -> {
            if (statement.getConnection().getAutoCommit()) {
                throw new RevocationOperationException(503);
            }
            for (int i = 0; i < params.length; i++) {
                statement.setObject(i + 1, params[i]);
            }
            if (!statement.execute()) {
                throw new RevocationOperationException(503);
            }
            try (var scope = statement.getResultSet()) {
                if (!scope.next() || scope.next()) {
                    throw new RevocationOperationException(503);
                }
            }
            if (!statement.getMoreResults()) {
                throw new RevocationOperationException(503);
            }
            try (var rows = statement.getResultSet()) {
                return new RowMapperResultSetExtractor<>(mapper).extractData(rows);
            }
        });
    }

    public State state(
            UUID user, UUID tenant, UUID session, String key, String role, boolean platform) {
        String target = tenant == null ? "" : tenant.toString();
        var rows =
                scopedRead(
                        """
                        SELECT set_config('bf.revision_tenant',?,true),
                               set_config('bf.auth_subject',?,true),
                               set_config('bf.support_tenant',?,true),
                               set_config('bf.support_session',?,true);
                        select clock_timestamp() checked_at, s.revision user_revision,u.status user_status,
                               ts.revision tenant_revision,t.status tenant_status,
                               exists(select 1 from auth_access_token_revocations r where r.token_key=?) revoked,
                               a.admin_id,a.tenant_id session_tenant,a.expires_at,a.revoked_at,
                               case when ? then u.role_code='SUPER_ADMIN' and u.tenant_id is null
                               else (u.tenant_id=? or (u.role_code='OWNER' and t.owner_id=u.id)) and (
                                   (not exists(select 1 from user_roles ur where ur.user_id=u.id) and u.role_code=?)
                                   or exists(select 1 from user_roles ur join roles rr on rr.id=ur.role_id
                                             where ur.user_id=u.id and rr.role_code=?)) end role_permitted
                        from users u left join auth_access_user_state s on s.user_id=u.id
                        left join tenants t on t.id=? left join auth_access_tenant_state ts on ts.tenant_id=t.id
                        left join tenant_support_access_logs a on a.id=? where u.id=?
                        """,
                        (rs, n) ->
                                new State(
                                        rs.getTimestamp("checked_at").toInstant(),
                                        rs.getObject("user_revision", Long.class),
                                        rs.getString("user_status"),
                                        rs.getObject("tenant_revision", Long.class),
                                        rs.getString("tenant_status"),
                                        rs.getBoolean("revoked"),
                                        rs.getObject("admin_id", UUID.class),
                                        rs.getObject("session_tenant", UUID.class),
                                        instant(rs.getTimestamp("expires_at")),
                                        instant(rs.getTimestamp("revoked_at")),
                                        rs.getBoolean("role_permitted")),
                        target,
                        user.toString(),
                        target,
                        session == null ? "" : session.toString(),
                        key,
                        platform,
                        tenant,
                        role,
                        role,
                        tenant,
                        session,
                        user);
        if (rows.isEmpty()) {
            throw new RevocationOperationException(401);
        }
        return rows.getFirst();
    }

    public boolean allowed(UUID tenant, String role, RolePermission permission) {
        jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenant.toString());
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT coalesce((SELECT allowed FROM role_permission_changes "
                        + "WHERE tenant_id=? AND role_code=? AND permission=? ORDER BY revision DESC LIMIT 1), true)",
                Boolean.class, tenant, role, permission.name()));
    }

    /** Optional server-side POS binding; absent bindings preserve existing credential behavior. */
    public void verifyPosBinding(String key, UUID user, UUID tenant, UUID branch) {
        var rows =
                scopedRead(
                        """
                        SELECT set_config('bf.pos_key',?,true);
                        SELECT user_id,tenant_id,branch_id,device_id,expires_at>clock_timestamp() live
                        FROM auth_pos_bindings WHERE token_key=? OR session_id=
                            (SELECT session_id FROM staff_refresh_access_tokens WHERE token_key=?)
                        """,
                        (r, n) ->
                                new PosBinding(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        r.getObject(3, UUID.class),
                                        r.getObject(4, UUID.class),
                                        r.getBoolean(5)),
                        key,
                        key,
                        key);
        if (rows.isEmpty()) {
            return;
        }
        if (rows.size() != 1) {
            throw new RevocationOperationException(401);
        }
        var binding = rows.getFirst();
        if (!binding.live()
                || !user.equals(binding.user())
                || !tenant.equals(binding.tenant())
                || !binding.branch().equals(branch)) {
            throw new RevocationOperationException(401);
        }
        jdbc.queryForObject(
                "SELECT set_config('app.tenant_id',?,true)", String.class, tenant.toString());
        jdbc.queryForObject(
                "SELECT set_config('app.branch_id',?,true)", String.class, branch.toString());
        Boolean active =
                jdbc.queryForObject(
                        "SELECT EXISTS(SELECT 1 FROM auth_pos_devices WHERE device_id=? AND"
                                + " tenant_id=? AND branch_id=? AND revoked_at IS NULL)",
                        Boolean.class,
                        binding.device(),
                        tenant,
                        branch);
        if (!Boolean.TRUE.equals(active)) {
            throw new RevocationOperationException(401);
        }
    }

    private record PosBinding(UUID user, UUID tenant, UUID branch, UUID device, boolean live) {}

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    public Instant supportDeadline(UUID id, UUID user, UUID tenant) {
        try {
            supportScope(tenant, id);
            var rows =
                    jdbc.query(
                            """
                            select expires_at from tenant_support_access_logs where id=? and admin_id=? and tenant_id=?
                             and revoked_at is null and expires_at>clock_timestamp() for update
                            """,
                            (rs, n) -> rs.getTimestamp(1).toInstant(),
                            id,
                            user,
                            tenant);
            if (rows.isEmpty() || !rows.getFirst().isAfter(now())) {
                throw new RevocationOperationException(401);
            }
            return rows.getFirst();
        } catch (DataAccessException unavailable) {
            throw new RevocationOperationException(503);
        }
    }

    public void revokeToken(String key, UUID user, Instant expiry) {
        jdbc.queryForObject("SELECT set_config('bf.revoke_user',?,true)", String.class, user.toString());
        jdbc.queryForObject("SELECT set_config('bf.logout_key',?,true)", String.class, key);
        int inserted =
                jdbc.update(
                        "insert into auth_access_token_revocations(token_key,user_id,expires_at)"
                                + " values (?,?,?) on conflict do nothing",
                        key,
                        user,
                        Timestamp.from(expiry));
        if (inserted == 1) {
            jdbc.update(
                    "insert into auth_access_revocation_events(event_key,user_id,action) values"
                            + " (?,?,'TOKEN_REVOKE')",
                    key,
                    user);
        }
        jdbc.update(
                """
                UPDATE staff_refresh_sessions SET revoked_at = clock_timestamp()
                WHERE id IN (SELECT session_id FROM staff_refresh_access_tokens WHERE token_key = ?)
                    AND revoked_at IS NULL
                """,
                key);
    }

    public void revokeUser(UUID user) {
        jdbc.queryForObject("SELECT set_config('bf.revoke_user',?,true)", String.class, user.toString());
        subject(user);
        if (jdbc.queryForList("select id from users where id=? for update", UUID.class, user)
                .isEmpty()) {
            throw new RevocationOperationException(401);
        }
        long revision =
                jdbc.queryForObject(
                        """
                        update auth_access_user_state set revision=revision+1 where user_id=? returning revision
                        """,
                        Long.class,
                        user);
        jdbc.update(
                "insert into auth_access_revocation_events(event_key,user_id,action) values"
                        + " (?,?,'USER_REVOKE')",
                "user:" + user + ":" + revision,
                user);
    }

    public void lockTenant(UUID tenant) {
        if (jdbc.queryForList("select id from tenants where id=? for update", UUID.class, tenant)
                .isEmpty()) {
            throw new RevocationOperationException(401);
        }
    }

    public void revokeTenant(UUID tenant) {
        revisionScope(tenant);
        jdbc.queryForObject("SELECT set_config('bf.revoke_target',?,true)", String.class, tenant.toString());
        var status =
                jdbc.queryForList(
                        "select status from tenants where id=? for update", String.class, tenant);
        if (status.isEmpty()) {
            throw new RevocationOperationException(401);
        }
        if (!"ACTIVE".equals(status.getFirst())) {
            return;
        }
        long revision =
                jdbc.queryForObject(
                        "update auth_access_tenant_state set revision=revision+1 where tenant_id=?"
                                + " returning revision",
                        Long.class,
                        tenant);
        jdbc.update(
                "insert into auth_access_revocation_events(event_key,tenant_id,action) values"
                        + " (?,?,'TENANT_REVOKE')",
                "tenant:" + tenant + ":" + revision,
                tenant);
    }

    public boolean tombstoned(String key) {
        return Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "select exists(select 1 from auth_access_token_revocations where"
                                + " token_key=?)",
                        Boolean.class,
                        key));
    }
}
