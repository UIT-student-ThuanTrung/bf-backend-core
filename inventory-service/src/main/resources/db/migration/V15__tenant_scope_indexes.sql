CREATE INDEX inventory_debt_adjustments_tenant_scope_idx
    ON inventory_debt_adjustments (tenant_id, branch_id, receipt_id);

CREATE INDEX inventory_outbox_audit_tenant_scope_idx
    ON inventory_outbox_audit (tenant_id, branch_id, created_at);

CREATE INDEX inventory_supplier_debts_tenant_scope_idx
    ON inventory_supplier_debts (tenant_id, branch_id, supplier_id);

CREATE INDEX production_allocations_tenant_scope_idx
    ON production_allocations (tenant_id, branch_id, lot_id);

CREATE INDEX production_deficits_tenant_scope_idx
    ON production_deficits (tenant_id, branch_id, ingredient_id);

CREATE INDEX production_pending_costs_tenant_scope_idx
    ON production_pending_costs (tenant_id, branch_id, ingredient_id);

CREATE INDEX production_reversals_tenant_scope_idx
    ON production_reversals (tenant_id, branch_id, batch_id);

CREATE INDEX receipt_accounting_restrictions_tenant_scope_idx
    ON receipt_accounting_restrictions (tenant_id, branch_id, receipt_id);
