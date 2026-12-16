package com.bf.inventory.repository;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.api.InventoryModels.Ingredient;
import com.bf.inventory.api.InventoryModels.Page;
import com.bf.inventory.api.InventoryModels.Receipt;
import com.bf.inventory.api.InventoryModels.Unit;
import com.bf.inventory.security.InventoryIdentity;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

/** Explicit SQL keeps RLS settings and inventory writes on the same transaction connection. */
@Repository
public class InventoryRepository {
    private final JdbcTemplate jdbc;

    public InventoryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public JdbcTemplate jdbc() {
        return jdbc;
    }

    /** Acquire before document/dedup/ingredient locks, never across an HTTP call. */
    public void lockBranch(InventoryIdentity identity) {
        if (identity == null || identity.tenantId() == null || identity.branchId() == null) {
            throw new InventoryException(403, "Verified tenant and branch required");
        }
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "Inventory branch gate requires a database transaction");
        }
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended(?,0))",
                Object.class,
                identity.tenantId() + ":" + identity.branchId() + ":INVENTORY_BRANCH");
    }

    /** Local commit cursor only; external sources must be certified separately. */
    public long localRevision(InventoryIdentity identity) {
        lockBranch(identity);
        return jdbc.queryForObject(
                "select coalesce((select revision from inventory_branch_revisions where tenant_id=? and branch_id=?),0)",
                Long.class,
                identity.tenantId(),
                identity.branchId());
    }

    /** Caller holds the branch gate while checking whether a legacy write is allowed. */
    public boolean hasOrderConsumptionStream(InventoryIdentity identity) {
        return Boolean.TRUE.equals(
                jdbc.queryForObject(
                        """
                select exists(select 1 from inventory_order_consumption_streams where tenant_id=? and branch_id=?)
                """,
                        Boolean.class,
                        identity.tenantId(),
                        identity.branchId()));
    }

    /** No automatic posting of a physical correction that crosses a counted cut. */
    public void rejectHistoricalStocktakeChange(
            InventoryIdentity identity, Collection<UUID> ingredients, Instant occurredAt) {
        for (UUID ingredient : ingredients) {
            boolean crossed =
                    jdbc.queryForObject(
                            """
                    select exists(select 1 from inventory_stocktake_details d
                    join inventory_stocktake_rounds r on r.tenant_id=d.tenant_id and r.branch_id=d.branch_id and r.round_id=d.round_id
                    join inventory_stocktakes s on s.tenant_id=r.tenant_id and s.branch_id=r.branch_id and s.stocktake_id=r.stocktake_id
                    where d.tenant_id=? and d.branch_id=? and d.ingredient_id=? and s.status<>'CANCELLED'
                    and (s.active_round_id=r.round_id or s.status='APPROVED') and r.snapshot_at>=?)
                    """,
                            Boolean.class,
                            identity.tenantId(),
                            identity.branchId(),
                            ingredient,
                            Timestamp.from(occurredAt));
            if (crossed) {
                throw new InventoryException(
                        409,
                        "LATE_STOCK_EVENT_REQUIRES_REVIEW",
                        "Physical event/correction crosses a stocktake cut; separate reconciliation is required, do "
                                + "not change its time to resubmit");
            }
        }
    }

    public void scope(InventoryIdentity identity) {
        if (Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "select rolsuper or rolbypassrls from pg_roles where rolname=current_user",
                        Boolean.class))) {
            throw new InventoryException(
                    503, "Inventory requires a runtime database role without RLS bypass");
        }
        jdbc.queryForObject(
                "select set_config('app.tenant_id', ?, true)",
                String.class,
                identity.tenantId().toString());
        jdbc.queryForObject(
                "select set_config('app.branch_id', ?, true)",
                String.class,
                identity.branchId() == null ? "" : identity.branchId().toString());
    }

    private final RowMapper<Ingredient> mapper =
            (r, n) ->
                    new Ingredient(
                            r.getObject("ingredient_id", UUID.class),
                            r.getObject("tenant_id", UUID.class),
                            r.getString("ingredient_code"),
                            r.getString("name"),
                            r.getString("kind"),
                            r.getString("base_unit"),
                            r.getString("group_name"),
                            r.getObject("default_supplier_id", UUID.class),
                            r.getBigDecimal("avg_cost"),
                            r.getBigDecimal("min_stock"),
                            r.getBoolean("is_active"),
                            r.getLong("version"),
                            List.of(),
                            r.getObject("shelf_life_minutes", Integer.class));

    public Ingredient get(UUID tenant, UUID id, boolean lock) {
        var rows =
                jdbc.query(
                        "select * from ingredients where tenant_id=? and ingredient_id=?"
                                + (lock ? " for update" : ""),
                        mapper,
                        tenant,
                        id);
        if (rows.isEmpty()) {
            throw new InventoryException(404, "Ingredient not found");
        }
        var i = rows.getFirst();
        var units =
                jdbc.query(
                        "select unit_name,factor_to_base from ingredient_units where tenant_id=? and ingredient_id=? order by unit_name",
                        (r, n) -> new Unit(r.getString(1), r.getBigDecimal(2)),
                        tenant,
                        id);
        return withUnits(i, units);
    }

    private Ingredient withUnits(Ingredient i, List<Unit> units) {
        return new Ingredient(
                i.ingredientId(),
                i.tenantId(),
                i.ingredientCode(),
                i.name(),
                i.kind(),
                i.baseUnit(),
                i.groupName(),
                i.defaultSupplierId(),
                i.avgCost(),
                i.minStock(),
                i.isActive(),
                i.version(),
                units,
                i.shelfLifeMinutes());
    }

    public Page<Ingredient> list(UUID tenant, String q, Boolean active, int page, int size) {
        String state = active == null ? null : active.toString();
        // Cast nullable bind explicitly so PostgreSQL can infer its type.
        String filter =
                " where tenant_id=? and position(lower(?) in lower(name))>0 and (cast(? as boolean) is null "
                        + "or is_active=cast(? as boolean))";
        long count =
                jdbc.queryForObject(
                        "select count(*) from ingredients" + filter,
                        Long.class,
                        tenant,
                        q,
                        state,
                        state);
        var rows =
                jdbc.query(
                        "select * from ingredients"
                                + filter
                                + " order by name,ingredient_id limit ? offset ?",
                        mapper,
                        tenant,
                        q,
                        state,
                        state,
                        size,
                        (long) page * size);
        if (!rows.isEmpty()) {
            var unitsById = new HashMap<UUID, List<Unit>>();
            var args = new ArrayList<Object>();
            args.add(tenant);
            for (var i : rows) {
                args.add(i.ingredientId());
            }
            String placeholders = String.join(",", Collections.nCopies(rows.size(), "?"));
            jdbc.query(
                    "select ingredient_id,unit_name,factor_to_base from ingredient_units where tenant_id=? and ingredient_id in ("
                            + placeholders
                            + ") order by unit_name",
                    (RowCallbackHandler)
                            r -> {
                                unitsById
                                        .computeIfAbsent(
                                                r.getObject(1, UUID.class),
                                                key -> new ArrayList<>())
                                        .add(new Unit(r.getString(2), r.getBigDecimal(3)));
                            },
                    args.toArray());
            rows =
                    rows.stream()
                            .map(
                                    i ->
                                            withUnits(
                                                    i,
                                                    unitsById.getOrDefault(
                                                            i.ingredientId(), List.of())))
                            .toList();
        }
        return new Page<>(rows, page, size, count, (count + size - 1) / size);
    }

    public boolean duplicateName(UUID tenant, String name, UUID excluding) {
        return jdbc.queryForObject(
                        "select count(*) from ingredients where tenant_id=? and lower(btrim(name))=lower(btrim(?)) and ingredient_id<>?",
                        Long.class,
                        tenant,
                        name,
                        excluding)
                > 0;
    }

    public void lockName(UUID tenant, String name) {
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended(? || ':' || lower(btrim(?)),0))",
                Object.class,
                tenant.toString(),
                name);
    }

    public List<Receipt> receipt(UUID tenant, UUID branch, UUID key) {
        return jdbc.query(
                "select * from stock_receipts where tenant_id=? and branch_id=? and confirm_key=?",
                (r, n) ->
                        new Receipt(
                                r.getObject("receipt_id", UUID.class),
                                r.getObject("ingredient_id", UUID.class),
                                r.getObject("tenant_id", UUID.class),
                                r.getObject("branch_id", UUID.class),
                                r.getObject("confirm_key", UUID.class),
                                r.getBigDecimal("quantity"),
                                r.getBigDecimal("unit_cost")),
                tenant,
                branch,
                key);
    }
}
