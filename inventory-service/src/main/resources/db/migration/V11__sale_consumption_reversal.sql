ALTER TABLE stock_movements DROP CONSTRAINT IF EXISTS stock_movements_reason_check;
ALTER TABLE stock_movements ADD CONSTRAINT stock_movements_reason_check
    CHECK (reason IN ('RECEIPT', 'RECEIPT_VOID', 'PRODUCTION', 'PRODUCTION_VOID', 'SALE', 'SALE_VOID', 'WASTE',
                      'STOCKTAKE_ADJUST'));

CREATE TABLE sale_consumption_reversals (
    source_part_id UUID NOT NULL,
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    sale_document_id UUID NOT NULL,
    reversal_document_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, branch_id, source_part_id),
    FOREIGN KEY (tenant_id, branch_id, sale_document_id)
        REFERENCES inventory_processing_documents(tenant_id, branch_id, document_id),
    FOREIGN KEY (tenant_id, branch_id, reversal_document_id)
        REFERENCES inventory_processing_documents(tenant_id, branch_id, document_id)
);

ALTER TABLE sale_consumption_reversals ENABLE ROW LEVEL SECURITY;
ALTER TABLE sale_consumption_reversals FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON sale_consumption_reversals
    USING (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
CREATE POLICY branch_isolation ON sale_consumption_reversals AS RESTRICTIVE
    USING (branch_id = nullif(current_setting('app.branch_id', true), '')::uuid)
    WITH CHECK (branch_id = nullif(current_setting('app.branch_id', true), '')::uuid);
CREATE TRIGGER immutable_sale_consumption_reversals
    BEFORE UPDATE OR DELETE ON sale_consumption_reversals
    FOR EACH ROW EXECUTE FUNCTION reject_inventory_history_change();
