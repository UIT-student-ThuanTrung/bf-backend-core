package com.bf.catalog.service;

import com.bf.common.exception.BadRequestException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.BranchSecurityResolver;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PriceActivity {
    private final JdbcTemplate jdbc;

    public enum Action { PRODUCT_PRICE, VARIANT_PRICE, BRANCH_PRICE }

    public record PriceActivityEntry(String eventKey, Instant occurredAt, UUID actorId, Action action,
            UUID resourceId, UUID detailId, String beforeValue, String afterValue) {}

    public record PriceActivityPage(UUID tenantId, UUID branchId, Instant fromInclusive, Instant toExclusive,
            List<PriceActivityEntry> entries, boolean hasMore) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public void prepare() {
        var tenant = TenantContextHolder.requireTenantId();
        var branch = BranchSecurityResolver.resolveBranchId(null);
        var actor = UUID.fromString(SecurityContextHolder.getContext().getAuthentication().getName());
        jdbc.queryForMap("""
                SELECT set_config('bf.price_tenant',?,true) AS tenant,
                       set_config('bf.price_branch',?,true) AS branch,
                       set_config('bf.price_actor',?,true) AS actor
                """, tenant.toString(), branch.toString(), actor.toString());
    }

    @Transactional(readOnly = true)
    public PriceActivityPage read(UUID actor, Action action, Instant from, Instant to, int page) {
        var tenant = TenantContextHolder.requireTenantId();
        var branch = BranchSecurityResolver.resolveBranchId(null);
        var now = Instant.now();
        var earliest = now.atZone(ZoneOffset.UTC).minusMonths(12).toInstant();
        var start = from == null ? earliest : from;
        var end = to == null ? now : to;
        if (page < 0 || page > 10000 || start.isBefore(earliest) || !start.isBefore(end)) {
            throw new BadRequestException("Invalid price activity filter");
        }
        prepare();
        String query = """
                SELECT event_id,occurred_at,actor_id,action,product_id,variant_id,old_price,new_price
                FROM price_activity WHERE tenant_id=? AND branch_id=? AND occurred_at>=? AND occurred_at<?
                """;
        var args = new ArrayList<Object>(List.of(tenant, branch, Timestamp.from(start), Timestamp.from(end)));
        if (actor != null) {
            query += " AND actor_id=?";
            args.add(actor);
        }
        if (action != null) {
            query += " AND action=?";
            args.add(action.name());
        }
        args.add(page * 50L);
        var rows = jdbc.query(query + " ORDER BY occurred_at DESC,event_id DESC LIMIT 51 OFFSET ?",
                (row, index) -> new PriceActivityEntry("P-" + row.getLong("event_id"),
                        row.getTimestamp("occurred_at").toInstant(), row.getObject("actor_id", UUID.class),
                        Action.valueOf(row.getString("action")), row.getObject("product_id", UUID.class),
                        row.getObject("variant_id", UUID.class), row.getString("old_price"), row.getString("new_price")),
                args.toArray());
        return new PriceActivityPage(tenant, branch, start, end, rows.stream().limit(50).toList(), rows.size() > 50);
    }
}
