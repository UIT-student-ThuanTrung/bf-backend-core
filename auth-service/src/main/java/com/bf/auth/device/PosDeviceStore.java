package com.bf.auth.device;

import com.bf.auth.exception.IdentityOperationException;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class PosDeviceStore {
    private final JdbcTemplate jdbc;

    public PosDeviceStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // Approval callers may enter without a transaction. Keep the RLS settings through actor validation.
    @Transactional(readOnly = true)
    public void prepare(PosDeviceApi.Scope scope) {
        prepareBranch(scope.tenant(), scope.branch());
        jdbc.queryForObject("SELECT set_config('bf.pos_key',?,true)", String.class, scope.key());
        validateActor(scope);
    }

    void prepareBranch(UUID tenant, UUID branch) {
        if (Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "SELECT rolsuper OR rolbypassrls FROM pg_roles WHERE rolname=current_user",
                        Boolean.class))) {
            throw new IllegalStateException("POS device runtime cannot bypass RLS");
        }
        jdbc.queryForObject(
                "SELECT set_config('app.tenant_id',?,true)",
                String.class,
                tenant.toString());
        jdbc.queryForObject(
                "SELECT set_config('app.branch_id',?,true)",
                String.class,
                branch.toString());
    }

    private void validateActor(PosDeviceApi.Scope scope) {
        Boolean valid =
                jdbc.queryForObject(
                        """
                        SELECT EXISTS(SELECT 1 FROM users u JOIN tenants t ON t.id=?
                        JOIN branches b ON b.id=? AND b.tenant_id=t.id AND b.status='ACTIVE'
                        WHERE u.id=? AND u.status='ACTIVE' AND u.role_code=? AND t.status='ACTIVE'
                        AND (CASE WHEN u.role_code='OWNER' THEN t.owner_id=u.id
                             ELSE u.tenant_id=t.id AND (u.branch_id IS NULL OR u.branch_id=b.id) END))
                        """,
                        Boolean.class,
                        scope.tenant(),
                        scope.branch(),
                        scope.actor(),
                        scope.role());
        if (!Boolean.TRUE.equals(valid)) {
            throw new IdentityOperationException(403, "POS_DEVICE_SCOPE_FORBIDDEN");
        }
    }

    public List<PosDeviceApi.Device> list(PosDeviceApi.Scope scope) {
        return list(scope.tenant(), scope.branch());
    }

    List<PosDeviceApi.Device> list(UUID tenant, UUID branch) {
        return jdbc.query(
                "SELECT * FROM auth_pos_devices WHERE tenant_id=? AND branch_id=? ORDER BY"
                        + " registered_at,device_id",
                PosDeviceStore::map,
                tenant,
                branch);
    }

    public Optional<PosDeviceApi.Device> find(PosDeviceApi.Scope scope, UUID id, boolean lock) {
        return jdbc
                .query(
                        "SELECT * FROM auth_pos_devices WHERE tenant_id=? AND branch_id=? AND"
                                + " device_id=?"
                                + (lock ? " FOR UPDATE" : ""),
                        PosDeviceStore::map,
                        scope.tenant(),
                        scope.branch(),
                        id)
                .stream()
                .findFirst();
    }

    public void lock(String identity) {
        jdbc.queryForObject(
                "SELECT pg_advisory_xact_lock(hashtextextended(?,0))",
                Object.class,
                "pos-device:" + identity);
    }

    public Optional<PosDeviceApi.Device> registration(PosDeviceApi.Scope scope, UUID operation) {
        return jdbc
                .query(
                        "SELECT * FROM auth_pos_devices WHERE tenant_id=? AND branch_id=? AND"
                                + " operation_id=?",
                        PosDeviceStore::map,
                        scope.tenant(),
                        scope.branch(),
                        operation)
                .stream()
                .findFirst();
    }

    public UUID insert(PosDeviceApi.Scope scope, PosDeviceApi.Registration registration) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO"
                    + " auth_pos_devices(device_id,tenant_id,branch_id,operation_id,label,registered_by)"
                    + " VALUES(?,?,?,?,?,?)",
                id,
                scope.tenant(),
                scope.branch(),
                registration.operationId(),
                registration.label().strip(),
                scope.actor());
        audit(scope, id, "REGISTER");
        return id;
    }

    public void lockBoundFamilies(PosDeviceApi.Scope scope, UUID device) {
        jdbc.query(
                """
                SELECT s.id FROM staff_refresh_sessions s WHERE s.id IN
                    (SELECT session_id FROM auth_pos_bindings WHERE tenant_id=? AND branch_id=? AND device_id=?)
                ORDER BY s.id FOR UPDATE
                """,
                (r, n) -> r.getObject(1, UUID.class),
                scope.tenant(),
                scope.branch(),
                device);
    }

    public void revoke(PosDeviceApi.Scope scope, UUID id) {
        int changed =
                jdbc.update(
                        "UPDATE auth_pos_devices SET revoked_at=clock_timestamp(),revoked_by=?"
                            + " WHERE tenant_id=? AND branch_id=? AND device_id=? AND revoked_at IS"
                            + " NULL",
                        scope.actor(),
                        scope.tenant(),
                        scope.branch(),
                        id);
        if (changed == 1) {
            jdbc.update(
                    "UPDATE staff_refresh_sessions SET revoked_at=clock_timestamp() WHERE id IN"
                            + " (SELECT session_id FROM auth_pos_bindings WHERE device_id=? AND"
                            + " tenant_id=? AND branch_id=?) AND revoked_at IS NULL",
                    id,
                    scope.tenant(),
                    scope.branch());
            audit(scope, id, "REVOKE");
        }
    }

    public PosDeviceApi.Family family(PosDeviceApi.Scope scope) {
        var rows =
                jdbc.query(
                        """
                        SELECT s.id,s.expires_at,s.revoked_at,clock_timestamp() now FROM staff_refresh_access_tokens a
                        JOIN staff_refresh_sessions s ON s.id=a.session_id
                        WHERE a.token_key=? AND s.user_id=? AND s.tenant_id=? AND s.branch_id=? FOR UPDATE OF s
                        """,
                        (r, n) -> {
                            if (r.getTimestamp("revoked_at") != null
                                    || !r.getTimestamp("expires_at").after(r.getTimestamp("now"))) {
                                throw new IdentityOperationException(
                                        401, "POS_DEVICE_SESSION_INVALID");
                            }
                            return new PosDeviceApi.Family(
                                    r.getObject("id", UUID.class),
                                    r.getTimestamp("expires_at").toInstant());
                        },
                        scope.key(),
                        scope.actor(),
                        scope.tenant(),
                        scope.branch());
        return rows.isEmpty() ? new PosDeviceApi.Family(null, scope.expiry()) : rows.getFirst();
    }

    public record Binding(UUID id, UUID device, UUID actor, UUID tenant, UUID branch) {}

    public Optional<Binding> binding(PosDeviceApi.Scope scope, UUID family) {
        return jdbc
                .query(
                        "SELECT binding_id,device_id,user_id,tenant_id,branch_id FROM"
                                + " auth_pos_bindings WHERE token_key=? OR (?::uuid IS NOT NULL AND"
                                + " session_id=?)",
                        (r, n) ->
                                new Binding(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        r.getObject(3, UUID.class),
                                        r.getObject(4, UUID.class),
                                        r.getObject(5, UUID.class)),
                        scope.key(),
                        family,
                        family)
                .stream()
                .findFirst();
    }

    public void bind(PosDeviceApi.Scope scope, PosDeviceApi.Family family, UUID device) {
        jdbc.update(
                """
                INSERT INTO auth_pos_bindings(binding_id,token_key,session_id,user_id,tenant_id,branch_id,device_id,expires_at)
                VALUES(?,?,?,?,?,?,?,?)
                """,
                UUID.randomUUID(),
                scope.key(),
                family.sessionId(),
                scope.actor(),
                scope.tenant(),
                scope.branch(),
                device,
                Timestamp.from(family.expiry()));
        audit(scope, device, "BIND");
    }

    private void audit(PosDeviceApi.Scope scope, UUID device, String action) {
        jdbc.update(
                "INSERT INTO auth_pos_device_audit(tenant_id,branch_id,device_id,actor_id,action)"
                        + " VALUES(?,?,?,?,?)",
                scope.tenant(),
                scope.branch(),
                device,
                scope.actor(),
                action);
    }

    private static PosDeviceApi.Device map(ResultSet r, int n) throws SQLException {
        Timestamp revoked = r.getTimestamp("revoked_at");
        return new PosDeviceApi.Device(
                r.getObject("device_id", UUID.class),
                r.getObject("tenant_id", UUID.class),
                r.getObject("branch_id", UUID.class),
                r.getString("label"),
                "POS",
                revoked == null ? "ACTIVE" : "REVOKED",
                r.getObject("registered_by", UUID.class),
                r.getTimestamp("registered_at").toInstant(),
                r.getObject("revoked_by", UUID.class),
                revoked == null ? null : revoked.toInstant());
    }
}
