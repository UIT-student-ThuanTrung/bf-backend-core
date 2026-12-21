package com.bf.auth.device;

import com.bf.auth.exception.IdentityOperationException;
import com.bf.common.multitenancy.TenantContextHolder;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OwnerActivity {
    public enum Action {
        STAFF_CREATE, STAFF_BRANCH, STAFF_UNLOCK, STAFF_LOCK, STAFF_RESTORE, STAFF_RESET, STAFF_PIN,
        ROLE_CHANGE, DEVICE_REGISTER, DEVICE_BIND, DEVICE_REVOKE
    }

    public record OwnerActivityEntry(String eventKey, Instant occurredAt, UUID actorId, Action action,
            UUID resourceId, UUID deviceId, String beforeValue, String afterValue) {}

    public record OwnerActivityPage(UUID tenantId, UUID branchId, Instant fromInclusive, Instant toExclusive,
            List<OwnerActivityEntry> entries, boolean hasMore) {}

    static final String PATH = "/api/v1/auth/owner-activity";
    private final PosDeviceService devices;
    private final JdbcTemplate jdbc;
    private final PosDeviceStore store;

    public OwnerActivity(PosDeviceService devices, JdbcTemplate jdbc, PosDeviceStore store) {
        this.devices = devices;
        this.jdbc = jdbc;
        this.store = store;
    }

    public void staff(UUID tenant, UUID staff, Action action, String before, String after) {
        // The branch of the authenticated operation is independent of the target account assignment.
        UUID branch = TenantContextHolder.getBranchId();
        if (branch == null || !tenant.equals(TenantContextHolder.requireTenantId())) {
            throw new IdentityOperationException(403, "STAFF_ACTIVITY_SCOPE_REQUIRED");
        }
        store.prepareBranch(tenant, branch);
        var actor = UUID.fromString(SecurityContextHolder.getContext().getAuthentication().getName());
        jdbc.update("""
                INSERT INTO staff_activity(event_id, tenant_id, branch_id, actor_id, staff_id, action,
                    previous_value, new_value) VALUES (?,?,?,?,?,?,?,?)
                """, UUID.randomUUID(), tenant, branch, actor, staff, action.name(), before, after);
    }

    @Transactional(readOnly = true)
    public OwnerActivityPage read(String token, UUID actor, Action action, Instant from, Instant to, int page) {
        var scope = devices.scope(token, "GET", PATH);
        if (!"OWNER".equals(scope.role()) || scope.branch() == null) {
            throw new IdentityOperationException(403, "OWNER_REQUIRED");
        }
        var now = Instant.now();
        var earliest = now.atZone(ZoneOffset.UTC).minusMonths(12).toInstant();
        var start = from == null || from.isBefore(earliest) ? earliest : from;
        var end = to == null ? now : to;
        if (page < 0 || page > 10000 || !start.isBefore(end)) {
            throw new IdentityOperationException(400, "INVALID_ACTIVITY_FILTER");
        }
        String query = """
                WITH events AS (
                    SELECT tenant_id,branch_id,'S-'||event_id key,occurred_at,actor_id,action,
                        staff_id resource,NULL::uuid device,previous_value,new_value FROM staff_activity
                    UNION ALL
                    SELECT tenant_id,branch_id,'D-'||event_id,created_at,actor_id,'DEVICE_'||action,
                        device_id,device_id,NULL,NULL FROM auth_pos_device_audit
                    UNION ALL
                    SELECT tenant_id,branch_id,'R-'||revision,changed_at,actor_id,'ROLE_CHANGE',
                        tenant_id,NULL,role_code||'/'||permission||'/'||previous_allowed,
                        role_code||'/'||permission||'/'||allowed FROM role_permission_changes
                )
                SELECT * FROM events WHERE tenant_id=? AND branch_id=? AND occurred_at>=? AND occurred_at<?
                """;
        var args = new ArrayList<Object>(List.of(scope.tenant(), scope.branch(), Timestamp.from(start), Timestamp.from(end)));
        if (actor != null) {
            query += " AND actor_id=?";
            args.add(actor);
        }
        if (action != null) {
            query += " AND action=?";
            args.add(action.name());
        }
        args.add(page * 50L);
        var rows = jdbc.query(query + " ORDER BY occurred_at DESC,key DESC LIMIT 51 OFFSET ?",
                (row, index) -> new OwnerActivityEntry(row.getString("key"), row.getTimestamp("occurred_at").toInstant(),
                        row.getObject("actor_id", UUID.class), Action.valueOf(row.getString("action")),
                        row.getObject("resource", UUID.class), row.getObject("device", UUID.class),
                        row.getString("previous_value"), row.getString("new_value")), args.toArray());
        return new OwnerActivityPage(scope.tenant(), scope.branch(), start, end, rows.stream().limit(50).toList(), rows.size() > 50);
    }
}
