package com.bf.inventory.audit;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.security.InventoryIdentity;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class InventoryActivity {
    private final InventoryRepository repo;

    public InventoryActivity(InventoryRepository repo) {
        this.repo = repo;
    }

    public enum ActivityKind {
        CREATE,
        COUNT,
        SUBMIT,
        REJECT,
        RECOUNT,
        CANCEL,
        APPROVE,
        STOCKTAKE_ADJUST,
        WASTE
    }

    public record ActivityEntry(
            String eventKey,
            Instant occurredAt,
            UUID actorId,
            ActivityKind action,
            UUID resourceId,
            UUID detailId,
            String beforeValue,
            String afterValue) {}

    public record ActivityPage(
            UUID tenantId,
            UUID branchId,
            Instant fromInclusive,
            Instant toExclusive,
            List<ActivityEntry> entries,
            boolean hasMore) {}

    // Do not select payload, notes, credentials or contact fields, including for export.
    private static final String EVENTS =
            """
            WITH events AS (
              SELECT 'S-' || audit_id AS event_key, created_at, actor_id, action,
                     stocktake_id AS resource_id, detail_id, before_value, after_value
              FROM inventory_stocktake_audit
              WHERE tenant_id=? AND branch_id=?
                AND action IN ('CREATE','COUNT','SUBMIT','REJECT','RECOUNT','CANCEL','APPROVE')
              UNION ALL
              SELECT 'M-' || movement_id, created_at, created_by, reason, ingredient_id, ref_id,
                     (balance_after-qty_change)::text, balance_after::text
              FROM stock_movements
              WHERE tenant_id=? AND branch_id=? AND reason IN ('STOCKTAKE_ADJUST','WASTE')
            )
            SELECT * FROM events WHERE created_at>=? AND created_at<?
            """;

    @Transactional(readOnly = true)
    public ActivityPage list(
            InventoryIdentity who,
            UUID actor,
            ActivityKind action,
            Instant from,
            Instant to,
            int page) {
        if (who == null
                || !"OWNER".equals(who.role())
                || who.tenantId() == null
                || who.branchId() == null
                || who.userId() == null) {
            throw new InventoryException(403, "OWNER_BRANCH_REQUIRED", "Owner branch required");
        }
        if (page < 0 || (from != null && to != null && !from.isBefore(to))) {
            throw new InventoryException(400, "INVALID_ACTIVITY_RANGE", "Invalid page or dates");
        }
        repo.scope(who);
        var bounds =
                repo.jdbc()
                        .queryForObject(
                                """
                                SELECT (now() AT TIME ZONE 'UTC' - interval '12 months') AT TIME ZONE 'UTC', now()
                                """,
                                (rs, n) ->
                                        List.of(
                                                rs.getTimestamp(1).toInstant(),
                                                rs.getTimestamp(2).toInstant()));
        var start = from == null || from.isBefore(bounds.getFirst()) ? bounds.getFirst() : from;
        var end = to == null || to.isAfter(bounds.getLast()) ? bounds.getLast() : to;
        var sql = new StringBuilder(EVENTS);
        var args =
                new ArrayList<Object>(
                        List.of(
                                who.tenantId(),
                                who.branchId(),
                                who.tenantId(),
                                who.branchId(),
                                Timestamp.from(start),
                                Timestamp.from(end)));
        if (actor != null) {
            sql.append(" AND actor_id=?");
            args.add(actor);
        }
        if (action != null) {
            sql.append(" AND action=?");
            args.add(action.name());
        }
        sql.append(" ORDER BY created_at DESC,event_key DESC LIMIT 51 OFFSET ?");
        args.add(page * 50L);
        var rows =
                repo.jdbc()
                        .query(
                                sql.toString(),
                                (r, n) ->
                                        new ActivityEntry(
                                                r.getString("event_key"),
                                                r.getTimestamp("created_at").toInstant(),
                                                r.getObject("actor_id", UUID.class),
                                                ActivityKind.valueOf(r.getString("action")),
                                                r.getObject("resource_id", UUID.class),
                                                r.getObject("detail_id", UUID.class),
                                                r.getString("before_value"),
                                                r.getString("after_value")),
                                args.toArray());
        return new ActivityPage(
                who.tenantId(),
                who.branchId(),
                start,
                end,
                rows.stream().limit(50).toList(),
                rows.size() > 50);
    }
}
