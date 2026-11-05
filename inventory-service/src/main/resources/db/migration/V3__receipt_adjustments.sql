ALTER TABLE inventory_valuation_events ADD COLUMN effective_order BIGINT;
ALTER TABLE inventory_supplier_debts ADD COLUMN settled_amount NUMERIC(14,0) NOT NULL DEFAULT 0 CHECK(settled_amount>=0 AND settled_amount<=amount);
CREATE TABLE receipt_accounting_restrictions (
    tenant_id UUID NOT NULL, branch_id UUID NOT NULL, receipt_id UUID PRIMARY KEY,
    period_locked BOOLEAN NOT NULL DEFAULT FALSE, official_invoice_id UUID,
    FOREIGN KEY(tenant_id,receipt_id) REFERENCES purchase_receipts(tenant_id,receipt_id)
);
CREATE TABLE receipt_adjustments (
    adjustment_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL,
    original_receipt_id UUID NOT NULL, replacement_receipt_id UUID NOT NULL,
    confirm_key UUID NOT NULL, fingerprint VARCHAR(64) NOT NULL, reason VARCHAR(500) NOT NULL,
    approval_id UUID NOT NULL, created_by UUID NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(tenant_id,original_receipt_id), UNIQUE(tenant_id,replacement_receipt_id), UNIQUE(tenant_id,branch_id,confirm_key),
    UNIQUE(tenant_id,adjustment_id),
    FOREIGN KEY(tenant_id,original_receipt_id) REFERENCES purchase_receipts(tenant_id,receipt_id),
    FOREIGN KEY(tenant_id,replacement_receipt_id) REFERENCES purchase_receipts(tenant_id,receipt_id)
);
CREATE TABLE receipt_reversal_lines (
    line_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL, adjustment_id UUID NOT NULL,
    original_line_id UUID NOT NULL, UNIQUE(tenant_id,line_id),
    FOREIGN KEY(tenant_id,adjustment_id) REFERENCES receipt_adjustments(tenant_id,adjustment_id),
    FOREIGN KEY(tenant_id,original_line_id) REFERENCES purchase_receipt_lines(tenant_id,line_id)
);
ALTER TABLE stock_movements DROP CONSTRAINT stock_movements_reason_check;
ALTER TABLE stock_movements ADD CHECK(reason IN ('RECEIPT','RECEIPT_VOID'));
ALTER TABLE stock_movements DROP CONSTRAINT stock_movements_ref_type_check;
ALTER TABLE stock_movements ADD CHECK(ref_type IN ('STOCK_RECEIPT','PURCHASE_RECEIPT_LINE','RECEIPT_REVERSAL_LINE'));
ALTER TABLE stock_movements ADD COLUMN reversal_line_id UUID GENERATED ALWAYS AS(CASE WHEN ref_type='RECEIPT_REVERSAL_LINE' THEN ref_id END) STORED;
ALTER TABLE stock_movements ADD FOREIGN KEY(tenant_id,reversal_line_id) REFERENCES receipt_reversal_lines(tenant_id,line_id);
CREATE TABLE inventory_valuation_adjustments (
    tenant_id UUID NOT NULL, ingredient_id UUID NOT NULL, adjustment_id UUID NOT NULL, movement_id BIGINT NOT NULL,
    previous_cost NUMERIC(14,2) NOT NULL, effective_cost NUMERIC(14,2) NOT NULL, value_delta NUMERIC(24,8) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY(tenant_id,adjustment_id,movement_id),
    FOREIGN KEY(tenant_id,adjustment_id) REFERENCES receipt_adjustments(tenant_id,adjustment_id),
    FOREIGN KEY(movement_id) REFERENCES stock_movements(movement_id)
);
CREATE TABLE inventory_debt_adjustments (
    tenant_id UUID NOT NULL, branch_id UUID NOT NULL, adjustment_id UUID PRIMARY KEY, receipt_id UUID NOT NULL,
    supplier_id UUID NOT NULL, amount NUMERIC(14,0) NOT NULL CHECK(amount<0), created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY(tenant_id,adjustment_id) REFERENCES receipt_adjustments(tenant_id,adjustment_id)
);
DO $$ DECLARE tab TEXT; BEGIN
    FOREACH tab IN ARRAY ARRAY['receipt_adjustments','receipt_reversal_lines','inventory_valuation_adjustments','inventory_debt_adjustments','receipt_accounting_restrictions'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',tab);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',tab);
        EXECUTE format('CREATE POLICY tenant_isolation ON %I USING(tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid) WITH CHECK(tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid)',tab);
    END LOOP;
    FOREACH tab IN ARRAY ARRAY['receipt_adjustments','receipt_reversal_lines','inventory_debt_adjustments','receipt_accounting_restrictions'] LOOP
        EXECUTE format('CREATE POLICY branch_isolation ON %I AS RESTRICTIVE USING(branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid) WITH CHECK(branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid)',tab);
    END LOOP;
END; $$;
CREATE TRIGGER immutable_receipt_adjustment BEFORE UPDATE OR DELETE ON receipt_adjustments FOR EACH ROW EXECUTE FUNCTION reject_inventory_history_change();
CREATE TRIGGER immutable_receipt_reversal BEFORE UPDATE OR DELETE ON receipt_reversal_lines FOR EACH ROW EXECUTE FUNCTION reject_inventory_history_change();
CREATE TRIGGER immutable_valuation_adjustment BEFORE UPDATE OR DELETE ON inventory_valuation_adjustments FOR EACH ROW EXECUTE FUNCTION reject_inventory_history_change();
