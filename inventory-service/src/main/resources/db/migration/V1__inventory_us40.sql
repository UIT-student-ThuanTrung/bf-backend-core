CREATE TABLE ingredients (
    ingredient_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    ingredient_code VARCHAR(50) NOT NULL CHECK (ingredient_code <> ''),
    name VARCHAR(120) NOT NULL CHECK (btrim(name) <> ''),
    kind VARCHAR(15) NOT NULL DEFAULT 'RAW' CHECK (kind = 'RAW'),
    base_unit VARCHAR(10) NOT NULL CHECK (btrim(base_unit) <> ''),
    group_name VARCHAR(60),
    default_supplier_id UUID,
    avg_cost NUMERIC(14,2) NOT NULL DEFAULT 0 CHECK (avg_cost >= 0),
    cost_quantity NUMERIC(12,3) NOT NULL DEFAULT 0 CHECK (cost_quantity >= 0),
    min_stock NUMERIC(12,3) NOT NULL CHECK (min_stock >= 0),
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    version BIGINT NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, ingredient_id),
    UNIQUE (tenant_id, ingredient_code)
);
CREATE INDEX ingredients_name_idx ON ingredients (tenant_id, lower(name), ingredient_id);
CREATE TABLE ingredient_units (
    tenant_id UUID NOT NULL,
    ingredient_id UUID NOT NULL,
    unit_name VARCHAR(20) NOT NULL CHECK (btrim(unit_name) <> ''),
    factor_to_base NUMERIC(14,4) NOT NULL CHECK (factor_to_base > 0),
    PRIMARY KEY (tenant_id, ingredient_id, unit_name),
    FOREIGN KEY (tenant_id, ingredient_id) REFERENCES ingredients (tenant_id, ingredient_id)
);
CREATE TABLE stock_receipts (
    receipt_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    ingredient_id UUID NOT NULL,
    source VARCHAR(10) NOT NULL CHECK (source = 'OPENING'),
    quantity NUMERIC(12,3) NOT NULL CHECK (quantity > 0),
    unit_cost NUMERIC(14,2) NOT NULL CHECK (unit_cost >= 0),
    confirm_key UUID NOT NULL,
    confirmed_by UUID NOT NULL,
    confirmed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (tenant_id, branch_id, confirm_key),
    UNIQUE (tenant_id, branch_id, ingredient_id),
    UNIQUE (tenant_id, receipt_id),
    FOREIGN KEY (tenant_id, ingredient_id) REFERENCES ingredients (tenant_id, ingredient_id)
);
CREATE TABLE stock_balances (
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    ingredient_id UUID NOT NULL,
    quantity NUMERIC(12,3) NOT NULL,
    PRIMARY KEY (tenant_id, branch_id, ingredient_id),
    FOREIGN KEY (tenant_id, ingredient_id) REFERENCES ingredients (tenant_id, ingredient_id)
);
CREATE TABLE stock_movements (
    movement_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    ingredient_id UUID NOT NULL,
    qty_change NUMERIC(12,3) NOT NULL CHECK (qty_change <> 0),
    balance_after NUMERIC(12,3) NOT NULL,
    reason VARCHAR(20) NOT NULL CHECK (reason = 'RECEIPT'),
    ref_id UUID NOT NULL,
    cost_at_moment NUMERIC(14,2) NOT NULL CHECK (cost_at_moment >= 0),
    created_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (tenant_id, ref_id),
    FOREIGN KEY (tenant_id, ingredient_id) REFERENCES ingredients (tenant_id, ingredient_id),
    FOREIGN KEY (tenant_id, ref_id) REFERENCES stock_receipts (tenant_id, receipt_id)
);
CREATE INDEX stock_movements_card_idx ON stock_movements (tenant_id, branch_id, ingredient_id, movement_id DESC);

-- Transaction-local settings fail closed when absent. Use a non-superuser runtime
-- role without BYPASSRLS; migrations use a separately provisioned owner role.
DO $$ DECLARE tab TEXT; BEGIN
    FOREACH tab IN ARRAY ARRAY['ingredients','ingredient_units','stock_receipts','stock_balances','stock_movements'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', tab);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', tab);
        EXECUTE format('CREATE POLICY tenant_isolation ON %I USING (tenant_id = nullif(current_setting(''app.tenant_id'', true), '''')::uuid) WITH CHECK (tenant_id = nullif(current_setting(''app.tenant_id'', true), '''')::uuid)', tab);
    END LOOP;
    FOREACH tab IN ARRAY ARRAY['stock_receipts','stock_balances','stock_movements'] LOOP
        EXECUTE format('CREATE POLICY branch_isolation ON %I AS RESTRICTIVE USING (branch_id = nullif(current_setting(''app.branch_id'', true), '''')::uuid) WITH CHECK (branch_id = nullif(current_setting(''app.branch_id'', true), '''')::uuid)', tab);
    END LOOP;
END; $$;
CREATE FUNCTION reject_inventory_history_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Inventory history is immutable'; END; $$;
CREATE TRIGGER immutable_movement BEFORE UPDATE OR DELETE ON stock_movements FOR EACH ROW EXECUTE FUNCTION reject_inventory_history_change();
CREATE TRIGGER immutable_receipt BEFORE UPDATE OR DELETE ON stock_receipts FOR EACH ROW EXECUTE FUNCTION reject_inventory_history_change();
