package com.bf.auth.device;

import com.bf.auth.exception.IdentityOperationException;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.UUID;

@Service
public class TakeawayService {
    static final String PATH = "/api/v1/auth/branches/current/takeaway-policy";
    private final PosDeviceService devices;
    private final PosDeviceStore store;
    private final JdbcTemplate jdbc;

    public TakeawayService(PosDeviceService devices, PosDeviceStore store, JdbcTemplate jdbc) {
        this.devices = devices;
        this.store = store;
        this.jdbc = jdbc;
    }

    public record TakeawayChange(
            @NotNull UUID branchId, UUID previousRevision, @NotNull Boolean takeawayEnabled,
            @NotBlank String timezone, @NotNull LocalTime businessDayStart,
            @NotNull Long queueStart, @NotNull Long queueLimit,
            @NotNull Instant validFrom, @NotNull Instant validUntil,
            @NotNull Boolean contactPolicyPublished, Integer contactRetentionDays) {
        void validate() {
            try {
                ZoneId.of(timezone);
            } catch (DateTimeException invalid) {
                throw invalidPolicy();
            }
            if (timezone.length() > 128 || businessDayStart.getSecond() != 0
                    || businessDayStart.getNano() != 0 || queueStart < 1
                    || queueLimit < queueStart || queueLimit > 9_999_999_999L
                    || !validUntil.isAfter(validFrom) || !validUntil.isAfter(Instant.now())
                    || validFrom.getNano() % 1000 != 0 || validUntil.getNano() % 1000 != 0
                    || contactPolicyPublished != (contactRetentionDays != null)
                    || (contactRetentionDays != null && (contactRetentionDays < 1 || contactRetentionDays > 7))) {
                throw invalidPolicy();
            }
        }

        private static IdentityOperationException invalidPolicy() {
            return new IdentityOperationException(400, "INVALID_TAKEAWAY_POLICY");
        }
    }

    public record TakeawayPolicy(
            UUID tenantId, UUID branchId, boolean takeawayEnabled, String timezone,
            LocalTime businessDayStart, long queueStart, long queueLimit, UUID revision,
            Instant validFrom, Instant validUntil, boolean contactPolicyPublished,
            Integer contactRetentionDays) {}

    private PosDeviceApi.Scope owner(String authorization, String method) {
        var actor = devices.scope(authorization, method, PATH);
        if (!"OWNER".equals(actor.role())) {
            throw new IdentityOperationException(403, "TAKEAWAY_OWNER_REQUIRED");
        }
        return actor;
    }

    @Transactional(readOnly = true)
    public TakeawayPolicy current(String authorization) {
        var actor = owner(authorization, "GET");
        return read(actor.tenant(), actor.branch());
    }

    @Transactional(readOnly = true)
    public TakeawayPolicy forOrder(UUID tenant, UUID branch) {
        store.prepareBranch(tenant, branch);
        var policy = read(tenant, branch);
        var now = Instant.now();
        if (now.isBefore(policy.validFrom()) || !now.isBefore(policy.validUntil())) {
            throw new IdentityOperationException(409, "TAKEAWAY_POLICY_INACTIVE");
        }
        return policy;
    }

    private TakeawayPolicy read(UUID tenant, UUID branch) {
        return jdbc.query(
                        """
                        SELECT p.* FROM auth_takeaway_policies p
                        JOIN branches b ON b.id=p.branch_id AND b.tenant_id=p.tenant_id
                        JOIN tenants t ON t.id=p.tenant_id
                        WHERE p.tenant_id=? AND p.branch_id=? AND b.status='ACTIVE' AND t.status='ACTIVE'
                        """,
                        (rs, i) -> new TakeawayPolicy(
                                tenant, branch, rs.getBoolean("enabled"), rs.getString("timezone"),
                                rs.getObject("day_start", LocalTime.class), rs.getLong("queue_start"),
                                rs.getLong("queue_limit"), rs.getObject("revision", UUID.class),
                                rs.getTimestamp("valid_from").toInstant(), rs.getTimestamp("valid_until").toInstant(),
                                rs.getObject("contact_days") != null, rs.getObject("contact_days", Integer.class)),
                        tenant, branch)
                .stream().findFirst()
                .orElseThrow(() -> new IdentityOperationException(404, "TAKEAWAY_POLICY_MISSING"));
    }

    @Transactional
    public TakeawayPolicy save(String authorization, TakeawayChange input) {
        var actor = owner(authorization, "PUT");
        if (!actor.branch().equals(input.branchId())) {
            throw new IdentityOperationException(403, "TAKEAWAY_BRANCH_MISMATCH");
        }
        input.validate();
        int rows = jdbc.update(
                """
                INSERT INTO auth_takeaway_policies AS p
                    (tenant_id,branch_id,revision,updated_by,enabled,timezone,day_start,
                     queue_start,queue_limit,valid_from,valid_until,contact_days)
                SELECT ?,?,?,?,?,?,?,?,?,?,?,? WHERE ?::uuid IS NULL OR EXISTS (
                    SELECT 1 FROM auth_takeaway_policies WHERE tenant_id=? AND branch_id=? AND revision=?)
                ON CONFLICT (tenant_id,branch_id) DO UPDATE SET
                    revision=excluded.revision,updated_by=excluded.updated_by,updated_at=clock_timestamp(),
                    enabled=excluded.enabled,timezone=excluded.timezone,day_start=excluded.day_start,
                    queue_start=excluded.queue_start,queue_limit=excluded.queue_limit,
                    valid_from=excluded.valid_from,valid_until=excluded.valid_until,contact_days=excluded.contact_days
                WHERE p.revision=?
                """,
                actor.tenant(), actor.branch(), UUID.randomUUID(), actor.actor(), input.takeawayEnabled(),
                input.timezone(), input.businessDayStart(), input.queueStart(), input.queueLimit(),
                Timestamp.from(input.validFrom()), Timestamp.from(input.validUntil()), input.contactRetentionDays(),
                input.previousRevision(), actor.tenant(), actor.branch(), input.previousRevision(), input.previousRevision());
        if (rows != 1) {
            throw new IdentityOperationException(409, "TAKEAWAY_POLICY_CHANGED");
        }
        return read(actor.tenant(), actor.branch());
    }
}
