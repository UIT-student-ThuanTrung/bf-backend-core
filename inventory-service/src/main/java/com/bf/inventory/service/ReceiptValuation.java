package com.bf.inventory.service;

import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Acquisition amounts, not rounded average costs, are retained for correction replay. */
public final class ReceiptValuation {
    private ReceiptValuation() {}
    public static void baseline(JdbcTemplate jdbc,UUID tenant,UUID ingredient,BigDecimal quantity,BigDecimal cost) {
        long count=jdbc.queryForObject("select count(*) from inventory_valuation_events where tenant_id=? and ingredient_id=?",Long.class,tenant,ingredient);
        if(count==0 && quantity.signum()>0)record(jdbc,tenant,ingredient,ingredient,null,quantity,quantity.multiply(cost));
    }
    public static void record(JdbcTemplate jdbc,UUID tenant,UUID ingredient,UUID ref,UUID receipt,BigDecimal quantity,BigDecimal amount) {
        jdbc.update("insert into inventory_valuation_events(tenant_id,branch_id,ingredient_id,ref_id,receipt_id,quantity,amount) values (?,nullif(current_setting('app.branch_id',true),'')::uuid,?,?,?,?,?)",tenant,ingredient,ref,receipt,quantity,amount);
    }
}
