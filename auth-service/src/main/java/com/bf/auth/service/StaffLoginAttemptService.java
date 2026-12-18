package com.bf.auth.service;

import com.bf.common.multitenancy.TenantContextHolder;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** The attempt row serializes PIN decisions across Auth instances. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class StaffLoginAttemptService {
    private final JdbcTemplate jdbc;

    public StaffLoginAttemptService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean lockAndCheck(UUID tenantId, String username) {
        scope(tenantId);
        jdbc.update(
                """
                INSERT INTO staff_login_attempts(tenant_id, username) VALUES (?, ?)
                ON CONFLICT DO NOTHING
                """,
                tenantId,
                username);
        jdbc.queryForObject(
                """
                SELECT failures FROM staff_login_attempts
                WHERE tenant_id = ? AND username = ? FOR UPDATE
                """,
                Integer.class,
                tenantId,
                username);

        // Evaluate wall time only after acquiring the lock, never transaction start time.
        return Boolean.TRUE.equals(
                jdbc.queryForObject(
                        """
                        SELECT locked_until > clock_timestamp() FROM staff_login_attempts
                        WHERE tenant_id = ? AND username = ?
                        """,
                        Boolean.class,
                        tenantId,
                        username));
    }

    public void failure(UUID tenantId, String username) {
        jdbc.update(
                """
                WITH decision AS MATERIALIZED (
                    SELECT clock_timestamp() AS now
                )
                UPDATE staff_login_attempts SET
                    failures = CASE WHEN locked_until <= decision.now THEN 1 ELSE failures + 1 END,
                    locked_until = CASE
                        WHEN locked_until <= decision.now THEN NULL
                        WHEN failures + 1 >= 5 THEN decision.now + INTERVAL '5 minutes'
                        ELSE NULL
                    END
                FROM decision WHERE tenant_id = ? AND username = ?
                """,
                tenantId,
                username);
    }

    public Map<String, Instant> findActiveLocks(UUID tenantId) {
        scope(tenantId);
        Map<String, Instant> activeLocks = new HashMap<>();
        jdbc.query(
                """
                SELECT username, locked_until
                FROM staff_login_attempts
                WHERE tenant_id = ? AND locked_until > clock_timestamp()
                """,
                rs -> {
                    String username = rs.getString("username");
                    Timestamp lockedUntil = rs.getTimestamp("locked_until");
                    if (username != null && lockedUntil != null) {
                        activeLocks.put(
                                username.toLowerCase(Locale.ROOT).trim(), lockedUntil.toInstant());
                    }
                },
                tenantId);
        return activeLocks;
    }

    public void clear(UUID tenantId, String username) {
        scope(tenantId);
        jdbc.update(
                """
                UPDATE staff_login_attempts SET failures = 0, locked_until = NULL
                WHERE tenant_id = ? AND username = ?
                """,
                tenantId,
                username);
    }

    private void scope(UUID tenantId) {
        if (!tenantId.equals(TenantContextHolder.requireTenantId())) {
            throw new IllegalStateException("Staff login tenant context mismatch");
        }
        jdbc.queryForObject(
                "SELECT set_config('app.tenant_id', ?, true)", String.class, tenantId.toString());
    }
}
