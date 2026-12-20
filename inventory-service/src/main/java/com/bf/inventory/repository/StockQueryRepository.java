package com.bf.inventory.repository;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.api.InventoryModels.Page;
import com.bf.inventory.api.StockQueryModels.Balance;
import com.bf.inventory.api.StockQueryModels.Movement;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

@Repository
public class StockQueryRepository {
    private static final String SOURCE_DOCUMENT =
            """
            case m.ref_type
              when 'STOCK_RECEIPT' then m.ref_id
              when 'PROCESS_LINE' then (select l.document_id from inventory_processing_lines l
                where l.line_id=m.ref_id and l.tenant_id=m.tenant_id and l.branch_id=m.branch_id)
              when 'PURCHASE_RECEIPT_LINE' then (select l.receipt_id from purchase_receipt_lines l
                where l.line_id=m.ref_id and l.tenant_id=m.tenant_id and l.branch_id=m.branch_id)
              when 'RECEIPT_REVERSAL_LINE' then (select l.receipt_id from receipt_reversal_lines r
                join purchase_receipt_lines l on l.line_id=r.original_line_id and l.tenant_id=r.tenant_id and l.branch_id=r.branch_id
                where r.line_id=m.ref_id and r.tenant_id=m.tenant_id and r.branch_id=m.branch_id)
              when 'STOCKTAKE_DETAIL' then (select r.stocktake_id from inventory_stocktake_details d
                join inventory_stocktake_rounds r on r.round_id=d.round_id and r.tenant_id=d.tenant_id and r.branch_id=d.branch_id
                where d.detail_id=m.ref_id and d.tenant_id=m.tenant_id and d.branch_id=m.branch_id)
            end as source_document_id
            """;
    private final JdbcTemplate jdbc;

    public StockQueryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static final String BALANCES =
            """
            from ingredients i left join stock_balances b
              on b.tenant_id=i.tenant_id and b.ingredient_id=i.ingredient_id and b.branch_id=?
            where i.tenant_id=?
              and (position(lower(?) in lower(i.name))>0 or position(lower(?) in lower(i.ingredient_code))>0)
              and (cast(? as boolean) is null or i.is_active=cast(? as boolean))
              and (cast(? as boolean) is null or (coalesce(b.quantity,0)<i.min_stock)=cast(? as boolean))
            """;
    private static final RowMapper<Balance> BALANCE =
            (r, n) ->
                    new Balance(
                            r.getObject("ingredient_id", UUID.class),
                            r.getObject("tenant_id", UUID.class),
                            r.getObject("branch_id", UUID.class),
                            r.getString("ingredient_code"),
                            r.getString("name"),
                            r.getString("base_unit"),
                            r.getBigDecimal("quantity"),
                            r.getBigDecimal("avg_cost"),
                            r.getBigDecimal("min_stock"),
                            r.getBigDecimal("stock_value"),
                            r.getBoolean("below_min"),
                            r.getBoolean("is_active"));

    public Page<Balance> balances(
            UUID tenant, UUID branch, String q, Boolean active, Boolean below, int page, int size) {
        String a = active == null ? null : active.toString(),
                low = below == null ? null : below.toString();
        Object[] filter = {branch, tenant, q, q, a, a, low, low};
        long count = jdbc.queryForObject("select count(*) " + BALANCES, Long.class, filter);
        var args = new ArrayList<Object>();
        args.add(branch);
        args.addAll(Arrays.asList(filter));
        args.add(size);
        args.add((long) page * size);
        var content =
                jdbc.query(
                        """
                        select i.ingredient_id,i.tenant_id,cast(? as uuid) as branch_id,i.ingredient_code,i.name,i.base_unit,
                          coalesce(b.quantity,0) as quantity,i.avg_cost,i.min_stock,
                            case when exists(select 1 from production_pending_costs pc where
                            pc.tenant_id=i.tenant_id and pc.ingredient_id=i.ingredient_id and not pc.resolved)
                            then null else round(coalesce(b.quantity,0)*i.avg_cost,0) end as stock_value,
                          coalesce(b.quantity,0)<i.min_stock as below_min,i.is_active
                        """
                                + BALANCES
                                + " order by i.name,i.ingredient_id limit ? offset ?",
                        BALANCE,
                        args.toArray());
        return new Page<>(content, page, size, count, (count + size - 1) / size);
    }

    public Balance balance(UUID tenant, UUID branch, UUID id) {
        var result =
                jdbc.query(
                        """
                        select i.ingredient_id,i.tenant_id,cast(? as uuid) as branch_id,i.ingredient_code,i.name,i.base_unit,
                          coalesce(b.quantity,0) as quantity,i.avg_cost,i.min_stock,
                            case when exists(select 1 from production_pending_costs pc where
                            pc.tenant_id=i.tenant_id and pc.ingredient_id=i.ingredient_id and not pc.resolved)
                            then null else round(coalesce(b.quantity,0)*i.avg_cost,0) end as stock_value,
                          coalesce(b.quantity,0)<i.min_stock as below_min,i.is_active
                        from ingredients i left join stock_balances b
                          on b.tenant_id=i.tenant_id and b.ingredient_id=i.ingredient_id and b.branch_id=?
                        where i.tenant_id=? and i.ingredient_id=?
                        """,
                        BALANCE,
                        branch,
                        branch,
                        tenant,
                        id);
        if (result.isEmpty()) {
            throw new InventoryException(404, "Ingredient not found");
        }
        return result.getFirst();
    }

    public Page<Movement> movements(
            UUID tenant,
            UUID branch,
            UUID ingredient,
            String reason,
            Instant from,
            Instant to,
            int page,
            int size) {
        String where = " where tenant_id=? and branch_id=? and ingredient_id=?";
        var args = new ArrayList<Object>(List.of(tenant, branch, ingredient));
        if (reason != null) {
            where += " and reason=?";
            args.add(reason);
        }
        if (from != null) {
            where += " and created_at>=?";
            args.add(Timestamp.from(from));
        }
        if (to != null) {
            where += " and created_at<?";
            args.add(Timestamp.from(to));
        }
        long count =
                jdbc.queryForObject(
                        "select count(*) from stock_movements" + where, Long.class, args.toArray());
        args.add(size);
        args.add((long) page * size);
        var content =
                jdbc.query(
                        "select m.*,"
                                + SOURCE_DOCUMENT
                                + """
                                , coalesce((select c.unit_cost from production_cost_resolutions c where
                                c.tenant_id=m.tenant_id and c.branch_id=m.branch_id and c.line_id=m.process_line_id), (select
                                a.effective_cost from inventory_valuation_adjustments a where a.tenant_id=m.tenant_id and
                                a.movement_id=m.movement_id order by a.created_at desc, a.adjustment_id desc limit 1),
                                m.cost_at_moment) as effective_cost, coalesce((select sum(a.value_delta) from
                                inventory_valuation_adjustments a where a.tenant_id=m.tenant_id and
                                a.movement_id=m.movement_id), 0) as valuation_adjustment from stock_movements m
                                """
                                + where
                                + " order by created_at desc,movement_id desc limit ? offset ?",
                        (r, n) ->
                                new Movement(
                                        r.getString("movement_id"),
                                        r.getObject("tenant_id", UUID.class),
                                        r.getObject("branch_id", UUID.class),
                                        r.getObject("ingredient_id", UUID.class),
                                        r.getBigDecimal("qty_change"),
                                        r.getBigDecimal("balance_after"),
                                        r.getString("reason"),
                                        r.getString("ref_type"),
                                        r.getObject("ref_id", UUID.class),
                                        r.getBigDecimal("cost_at_moment"),
                                        r.getTimestamp("created_at").toInstant(),
                                        r.getObject("created_by", UUID.class),
                                        r.getBigDecimal("effective_cost"),
                                        r.getBigDecimal("valuation_adjustment"),
                                        r.getObject("source_document_id", UUID.class)),
                        args.toArray());
        return new Page<>(content, page, size, count, (count + size - 1) / size);
    }
}
