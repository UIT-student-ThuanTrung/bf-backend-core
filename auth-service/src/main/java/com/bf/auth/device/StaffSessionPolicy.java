package com.bf.auth.device;

import com.bf.auth.exception.IdentityOperationException;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class StaffSessionPolicy {
    static final String PATH = "/api/v1/auth/branches/current/session-policy";
    static final String LOCKED = "/api/v1/auth/staffs/locked";
    private final JdbcTemplate jdbc;
    private final PosDeviceService devices;

    public StaffSessionPolicy(JdbcTemplate jdbc, PosDeviceService devices) {
        this.jdbc = jdbc;
        this.devices = devices;
    }

    public record SessionPolicy(UUID tenantId, UUID branchId, int idleMinutes, boolean keepKds) {}

    public record ChangeSessionPolicy(@NotNull @Positive Integer idleMinutes, @NotNull Boolean keepKds) {}

    public record LockedStaff(UUID staffId, String username, String fullName, UUID tenantId, UUID branchId) {}

    @Transactional(readOnly = true)
    public SessionPolicy read(String authorization) {
        var scope = devices.sessionPolicyReader(authorization);
        return jdbc.query(
                "SELECT idle_minutes,keep_kds FROM branch_session_policy WHERE tenant_id=? AND branch_id=?",
                (rs, n) -> new SessionPolicy(scope.tenant(), scope.branch(), rs.getInt(1), rs.getBoolean(2)),
                scope.tenant(), scope.branch()).stream().findFirst()
                .orElseGet(() -> new SessionPolicy(scope.tenant(), scope.branch(), 15, false));
    }

    private PosDeviceApi.Scope manager(String authorization, String method, String path) {
        var scope = devices.scope(authorization, method, path);
        if (!"OWNER".equals(scope.role()) && !"MANAGER".equals(scope.role())) {
            throw new IdentityOperationException(403, "STAFF_POLICY_FORBIDDEN");
        }
        return scope;
    }

    @Transactional
    public SessionPolicy update(String authorization, ChangeSessionPolicy request) {
        var scope = manager(authorization, "PUT", PATH);
        jdbc.update("""
                INSERT INTO branch_session_policy(tenant_id,branch_id,idle_minutes,keep_kds,changed_by)
                VALUES (?,?,?,?,?)
                ON CONFLICT (tenant_id,branch_id) DO UPDATE
                SET idle_minutes=excluded.idle_minutes,keep_kds=excluded.keep_kds,
                    changed_by=excluded.changed_by,changed_at=clock_timestamp()
                """, scope.tenant(), scope.branch(), request.idleMinutes(), request.keepKds(), scope.actor());
        return new SessionPolicy(scope.tenant(), scope.branch(), request.idleMinutes(), request.keepKds());
    }

    @Transactional(readOnly = true)
    public List<LockedStaff> locked(String authorization) {
        var scope = manager(authorization, "GET", LOCKED);
        return jdbc.query("""
                SELECT u.id,u.username,u.full_name FROM users u
                JOIN staff_login_attempts a ON a.tenant_id=u.tenant_id AND a.username=lower(trim(u.username))
                WHERE u.tenant_id=? AND u.branch_id=? AND u.status='ACTIVE'
                  AND u.role_code IN ('CASHIER','WAITER','KITCHEN','STOREKEEPER','MANAGER')
                  AND a.locked_until > clock_timestamp() ORDER BY u.full_name,u.id
                """, (rs, n) -> new LockedStaff(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getString(3), scope.tenant(), scope.branch()), scope.tenant(), scope.branch());
    }
}
