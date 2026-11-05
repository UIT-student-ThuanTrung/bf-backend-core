CREATE TABLE inventory_suppliers (
    supplier_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, name VARCHAR(160) NOT NULL,
    phone VARCHAR(15), tax_code VARCHAR(14), is_active BOOLEAN NOT NULL DEFAULT TRUE,
    UNIQUE(tenant_id,supplier_id)
);
CREATE TABLE inventory_receipt_settings (
    tenant_id UUID PRIMARY KEY,
    warning_percent NUMERIC(9,3) NOT NULL DEFAULT 20 CHECK(warning_percent>0),
    approval_percent NUMERIC(9,3) NOT NULL DEFAULT 50 CHECK(approval_percent>warning_percent),
    version BIGINT NOT NULL DEFAULT 0
);
CREATE SEQUENCE purchase_confirmation_seq;
CREATE TABLE purchase_receipts (
    receipt_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL,
    supplier_id UUID, status VARCHAR(12) NOT NULL DEFAULT 'DRAFT' CHECK(status IN ('DRAFT','CONFIRMED')),
    payment_mode VARCHAR(5) NOT NULL CHECK(payment_mode IN ('PAID','DEBT')),
    fund VARCHAR(4) CHECK(fund IN ('CASH','BANK')), total_amount NUMERIC(14,0) NOT NULL DEFAULT 0 CHECK(total_amount>=0),
    create_key UUID NOT NULL, create_fingerprint VARCHAR(64) NOT NULL, confirm_key UUID,
    version BIGINT NOT NULL DEFAULT 0, created_by UUID NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    confirmed_by UUID, confirmed_at TIMESTAMPTZ, confirmed_seq BIGINT,
    warning_acknowledged BOOLEAN NOT NULL DEFAULT FALSE, approval_id UUID,
    warning_percent NUMERIC(9,3), approval_percent NUMERIC(9,3),
    UNIQUE(tenant_id,receipt_id), UNIQUE(tenant_id,branch_id,create_key), UNIQUE(tenant_id,branch_id,confirm_key),
    FOREIGN KEY(tenant_id,supplier_id) REFERENCES inventory_suppliers(tenant_id,supplier_id)
);
CREATE TABLE purchase_receipt_lines (
    line_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL, receipt_id UUID NOT NULL,
    position INT NOT NULL CHECK(position>=0), ingredient_id UUID NOT NULL, raw_name VARCHAR(200) NOT NULL,
    purchase_unit VARCHAR(20) NOT NULL, quantity NUMERIC(12,3) NOT NULL CHECK(quantity>0),
    unit_price NUMERIC(14,2) NOT NULL CHECK(unit_price>=0), zero_price_reason VARCHAR(255),
    conversion_factor NUMERIC(12,4), base_quantity NUMERIC(12,3), line_total NUMERIC(14,0),
    baseline_price NUMERIC(20,8), base_unit_price NUMERIC(20,8), price_change_percent NUMERIC(20,8),
    UNIQUE(tenant_id,line_id), UNIQUE(tenant_id,receipt_id,position),
    FOREIGN KEY(tenant_id,receipt_id) REFERENCES purchase_receipts(tenant_id,receipt_id),
    FOREIGN KEY(tenant_id,ingredient_id) REFERENCES ingredients(tenant_id,ingredient_id),
    CHECK(unit_price>0 OR nullif(btrim(zero_price_reason),'') IS NOT NULL)
);
CREATE TABLE inventory_supplier_debts (
    tenant_id UUID NOT NULL, branch_id UUID NOT NULL, receipt_id UUID PRIMARY KEY, supplier_id UUID NOT NULL,
    amount NUMERIC(14,0) NOT NULL CHECK(amount>0), created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY(tenant_id,receipt_id) REFERENCES purchase_receipts(tenant_id,receipt_id),
    FOREIGN KEY(tenant_id,supplier_id) REFERENCES inventory_suppliers(tenant_id,supplier_id)
);
CREATE TABLE inventory_receipt_outbox (
    event_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL, receipt_id UUID NOT NULL,
    fund VARCHAR(4) NOT NULL CHECK(fund IN ('CASH','BANK')), amount NUMERIC(14,0) NOT NULL CHECK(amount>0),
    status VARCHAR(12) NOT NULL DEFAULT 'PENDING' CHECK(status IN ('PENDING','DELIVERED','DEAD')),
    attempts INT NOT NULL DEFAULT 0, next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(tenant_id,receipt_id), FOREIGN KEY(tenant_id,receipt_id) REFERENCES purchase_receipts(tenant_id,receipt_id)
);
ALTER TABLE stock_movements ADD COLUMN ref_type VARCHAR(24) NOT NULL DEFAULT 'STOCK_RECEIPT'
    CHECK(ref_type IN ('STOCK_RECEIPT','PURCHASE_RECEIPT_LINE'));
ALTER TABLE stock_movements DROP CONSTRAINT stock_movements_tenant_id_ref_id_fkey;
ALTER TABLE stock_movements ADD COLUMN opening_receipt_id UUID GENERATED ALWAYS AS
    (CASE WHEN ref_type='STOCK_RECEIPT' THEN ref_id END) STORED;
ALTER TABLE stock_movements ADD COLUMN purchase_line_id UUID GENERATED ALWAYS AS
    (CASE WHEN ref_type='PURCHASE_RECEIPT_LINE' THEN ref_id END) STORED;
ALTER TABLE stock_movements ADD FOREIGN KEY(tenant_id,opening_receipt_id) REFERENCES stock_receipts(tenant_id,receipt_id);
ALTER TABLE stock_movements ADD FOREIGN KEY(tenant_id,purchase_line_id) REFERENCES purchase_receipt_lines(tenant_id,line_id);
CREATE INDEX purchase_receipt_branch_idx ON purchase_receipts(tenant_id,branch_id,created_at DESC,receipt_id);
CREATE INDEX purchase_line_ingredient_idx ON purchase_receipt_lines(tenant_id,ingredient_id,receipt_id);
-- Tenant-wide cost/price projections are deliberately separate from branch operational rows.
CREATE TABLE inventory_valuation_events (
    event_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID, ingredient_id UUID NOT NULL,
    ref_id UUID NOT NULL, receipt_id UUID, quantity NUMERIC(12,3) NOT NULL,
    amount NUMERIC(24,8) NOT NULL CHECK(amount>=0), active BOOLEAN NOT NULL DEFAULT TRUE,
    UNIQUE(tenant_id,ingredient_id,ref_id), FOREIGN KEY(tenant_id,ingredient_id) REFERENCES ingredients(tenant_id,ingredient_id)
);
CREATE TABLE inventory_last_purchase_prices (
    tenant_id UUID NOT NULL, ingredient_id UUID NOT NULL, receipt_id UUID NOT NULL,
    base_unit_price NUMERIC(20,8) NOT NULL CHECK(base_unit_price>0),
    PRIMARY KEY(tenant_id,ingredient_id), FOREIGN KEY(tenant_id,ingredient_id) REFERENCES ingredients(tenant_id,ingredient_id)
);
DO $$ DECLARE tab TEXT; BEGIN
    FOREACH tab IN ARRAY ARRAY['inventory_suppliers','inventory_receipt_settings','purchase_receipts','purchase_receipt_lines','inventory_supplier_debts','inventory_receipt_outbox','inventory_valuation_events','inventory_last_purchase_prices'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',tab);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',tab);
        EXECUTE format('CREATE POLICY tenant_isolation ON %I USING (tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid) WITH CHECK (tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid)',tab);
    END LOOP;
    FOREACH tab IN ARRAY ARRAY['purchase_receipts','purchase_receipt_lines','inventory_supplier_debts','inventory_receipt_outbox'] LOOP
        EXECUTE format('CREATE POLICY branch_isolation ON %I AS RESTRICTIVE USING (branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid) WITH CHECK (branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid)',tab);
    END LOOP;
END; $$;
CREATE FUNCTION protect_purchase_receipt() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status='CONFIRMED' THEN RAISE EXCEPTION 'Confirmed receipt is immutable'; END IF;
    RETURN NEW;
END; $$;
CREATE TRIGGER immutable_confirmed_purchase BEFORE UPDATE OR DELETE ON purchase_receipts FOR EACH ROW EXECUTE FUNCTION protect_purchase_receipt();
CREATE FUNCTION protect_purchase_line() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS(SELECT 1 FROM purchase_receipts WHERE receipt_id=OLD.receipt_id AND status='CONFIRMED')
        THEN RAISE EXCEPTION 'Confirmed receipt line is immutable'; END IF;
    IF TG_OP='DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END; $$;
CREATE TRIGGER immutable_confirmed_purchase_line BEFORE UPDATE OR DELETE ON purchase_receipt_lines FOR EACH ROW EXECUTE FUNCTION protect_purchase_line();
