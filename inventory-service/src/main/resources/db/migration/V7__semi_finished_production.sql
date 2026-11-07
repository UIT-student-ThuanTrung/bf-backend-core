ALTER TABLE ingredients DROP CONSTRAINT ingredients_kind_check;
ALTER TABLE ingredients ADD CONSTRAINT ingredients_kind_check CHECK(kind IN ('RAW','SEMI_FINISHED'));
ALTER TABLE ingredients ADD COLUMN shelf_life_minutes INTEGER;
ALTER TABLE ingredients ADD CHECK((kind='RAW' AND shelf_life_minutes IS NULL) OR (kind='SEMI_FINISHED' AND shelf_life_minutes>0 AND shelf_life_minutes IS NOT NULL));

CREATE TABLE production_batches (
    batch_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL,
    recipe_id UUID NOT NULL, ingredient_id UUID NOT NULL, planned_output NUMERIC(12,3) NOT NULL CHECK(planned_output>0),
    recipe_snapshot TEXT NOT NULL, status VARCHAR(10) NOT NULL DEFAULT 'DRAFT' CHECK(status IN ('DRAFT','POSTED','CANCELLED')),
    version BIGINT NOT NULL DEFAULT 0, created_by UUID NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE(tenant_id,branch_id,batch_id), FOREIGN KEY(tenant_id,ingredient_id) REFERENCES ingredients(tenant_id,ingredient_id)
);
CREATE TABLE inventory_processing_documents (
    document_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL,
    operation VARCHAR(12) NOT NULL CHECK(operation IN ('PRODUCTION','SALE','WASTE','REVERSAL')),
    operation_key UUID NOT NULL, fingerprint VARCHAR(64) NOT NULL, payload TEXT NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL, created_by UUID NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    abnormal_loss NUMERIC(24,8) NOT NULL DEFAULT 0 CHECK(abnormal_loss>=0), reason VARCHAR(500),
    UNIQUE(tenant_id,branch_id,operation,operation_key), UNIQUE(tenant_id,branch_id,document_id)
);
CREATE TABLE inventory_processing_lines (
    line_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL, document_id UUID NOT NULL,
    ingredient_id UUID NOT NULL, quantity NUMERIC(12,3) NOT NULL CHECK(quantity<>0),
    unit_cost NUMERIC(14,2) CHECK(unit_cost>=0),
    UNIQUE(tenant_id,branch_id,line_id), UNIQUE(tenant_id,line_id),
    FOREIGN KEY(tenant_id,branch_id,document_id) REFERENCES inventory_processing_documents(tenant_id,branch_id,document_id),
    FOREIGN KEY(tenant_id,ingredient_id) REFERENCES ingredients(tenant_id,ingredient_id)
);
CREATE TABLE production_lots (
    lot_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL, ingredient_id UUID NOT NULL,
    batch_id UUID NOT NULL, output_line_id UUID NOT NULL, produced_at TIMESTAMPTZ NOT NULL, expires_at TIMESTAMPTZ NOT NULL,
    received_quantity NUMERIC(12,3) NOT NULL CHECK(received_quantity>0), remaining_quantity NUMERIC(12,3) NOT NULL CHECK(remaining_quantity>=0),
    blocked BOOLEAN NOT NULL DEFAULT FALSE, CHECK(expires_at>produced_at), CHECK(remaining_quantity<=received_quantity),
    UNIQUE(tenant_id,branch_id,lot_id), UNIQUE(tenant_id,branch_id,batch_id),
    FOREIGN KEY(tenant_id,branch_id,batch_id) REFERENCES production_batches(tenant_id,branch_id,batch_id),
    FOREIGN KEY(tenant_id,branch_id,output_line_id) REFERENCES inventory_processing_lines(tenant_id,branch_id,line_id),
    FOREIGN KEY(tenant_id,ingredient_id) REFERENCES ingredients(tenant_id,ingredient_id)
);
CREATE INDEX production_lots_fefo ON production_lots(tenant_id,branch_id,ingredient_id,expires_at,produced_at,lot_id);
CREATE TABLE production_allocations (
    allocation_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL, lot_id UUID NOT NULL, line_id UUID NOT NULL,
    quantity NUMERIC(12,3) NOT NULL CHECK(quantity>0), reconciled BOOLEAN NOT NULL DEFAULT FALSE, created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY(tenant_id,branch_id,lot_id) REFERENCES production_lots(tenant_id,branch_id,lot_id),
    FOREIGN KEY(tenant_id,branch_id,line_id) REFERENCES inventory_processing_lines(tenant_id,branch_id,line_id)
);
CREATE TABLE production_deficits (
    line_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL, ingredient_id UUID NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL, original_quantity NUMERIC(12,3) NOT NULL CHECK(original_quantity>0),
    outstanding_quantity NUMERIC(12,3) NOT NULL CHECK(outstanding_quantity>=0 AND outstanding_quantity<=original_quantity),
    FOREIGN KEY(tenant_id,branch_id,line_id) REFERENCES inventory_processing_lines(tenant_id,branch_id,line_id),
    FOREIGN KEY(tenant_id,ingredient_id) REFERENCES ingredients(tenant_id,ingredient_id)
);
CREATE TABLE production_cost_resolutions (
    resolution_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL, line_id UUID NOT NULL,
    unit_cost NUMERIC(14,2) NOT NULL CHECK(unit_cost>=0), resolved_by UUID NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE(tenant_id,branch_id,line_id), FOREIGN KEY(tenant_id,branch_id,line_id) REFERENCES inventory_processing_lines(tenant_id,branch_id,line_id)
);
CREATE TABLE production_reversals (
    batch_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL, document_id UUID NOT NULL,
    FOREIGN KEY(tenant_id,branch_id,batch_id) REFERENCES production_batches(tenant_id,branch_id,batch_id),
    FOREIGN KEY(tenant_id,branch_id,document_id) REFERENCES inventory_processing_documents(tenant_id,branch_id,document_id)
);
-- Tenant-wide projection, like inventory_valuation_events, for shared ingredient costing.
CREATE TABLE production_pending_costs (
    tenant_id UUID NOT NULL, branch_id UUID NOT NULL, ingredient_id UUID NOT NULL, line_id UUID PRIMARY KEY,
    quantity NUMERIC(12,3) NOT NULL, resolved BOOLEAN NOT NULL DEFAULT FALSE,
    reference_order BIGINT GENERATED ALWAYS AS IDENTITY,
    FOREIGN KEY(tenant_id,branch_id,line_id) REFERENCES inventory_processing_lines(tenant_id,branch_id,line_id)
);
ALTER TABLE production_pending_costs ENABLE ROW LEVEL SECURITY;
ALTER TABLE production_pending_costs FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON production_pending_costs USING(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid) WITH CHECK(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid);
CREATE FUNCTION track_pending_production_cost() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
    INSERT INTO production_pending_costs(tenant_id,branch_id,ingredient_id,line_id,quantity,resolved)
        VALUES(NEW.tenant_id,NEW.branch_id,NEW.ingredient_id,NEW.line_id,NEW.quantity,NEW.unit_cost IS NOT NULL); RETURN NEW;
END; $$;
CREATE TRIGGER track_processing_cost AFTER INSERT ON inventory_processing_lines FOR EACH ROW EXECUTE FUNCTION track_pending_production_cost();
CREATE FUNCTION resolve_pending_production_cost() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
    UPDATE production_pending_costs SET resolved=TRUE WHERE tenant_id=NEW.tenant_id AND branch_id=NEW.branch_id AND line_id=NEW.line_id; RETURN NEW;
END; $$;
CREATE TRIGGER resolve_processing_cost AFTER INSERT ON production_cost_resolutions FOR EACH ROW EXECUTE FUNCTION resolve_pending_production_cost();
ALTER TABLE stock_movements DROP CONSTRAINT stock_movements_reason_check;
ALTER TABLE stock_movements ADD CHECK(reason IN ('RECEIPT','RECEIPT_VOID','PRODUCTION','PRODUCTION_VOID','SALE','WASTE'));
ALTER TABLE stock_movements DROP CONSTRAINT stock_movements_ref_type_check;
ALTER TABLE stock_movements ADD CHECK(ref_type IN ('STOCK_RECEIPT','PURCHASE_RECEIPT_LINE','RECEIPT_REVERSAL_LINE','PROCESS_LINE'));
ALTER TABLE stock_movements ALTER COLUMN cost_at_moment DROP NOT NULL;
ALTER TABLE stock_movements ADD COLUMN process_line_id UUID GENERATED ALWAYS AS(CASE WHEN ref_type='PROCESS_LINE' THEN ref_id END) STORED;
ALTER TABLE stock_movements ADD FOREIGN KEY(tenant_id,process_line_id) REFERENCES inventory_processing_lines(tenant_id,line_id);
ALTER TABLE stock_movements ADD CHECK(cost_at_moment IS NOT NULL OR ref_type='PROCESS_LINE');

DO $$ DECLARE tab TEXT; BEGIN
    FOREACH tab IN ARRAY ARRAY['production_batches','inventory_processing_documents','inventory_processing_lines','production_lots','production_allocations','production_deficits','production_cost_resolutions','production_reversals'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',tab);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',tab);
        EXECUTE format('CREATE POLICY tenant_isolation ON %I USING(tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid) WITH CHECK(tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid)',tab);
        EXECUTE format('CREATE POLICY branch_isolation ON %I AS RESTRICTIVE USING(branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid) WITH CHECK(branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid)',tab);
    END LOOP;
    FOREACH tab IN ARRAY ARRAY['inventory_processing_documents','inventory_processing_lines','production_allocations','production_cost_resolutions','production_reversals'] LOOP
        EXECUTE format('CREATE TRIGGER immutable_processing BEFORE UPDATE OR DELETE ON %I FOR EACH ROW EXECUTE FUNCTION reject_inventory_history_change()',tab);
    END LOOP;
END; $$;
CREATE FUNCTION protect_posted_production() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
    IF OLD.status<>'DRAFT' THEN RAISE EXCEPTION 'Posted/cancelled production is immutable'; END IF;
    RETURN NEW;
END; $$;
CREATE TRIGGER production_immutable BEFORE UPDATE OR DELETE ON production_batches FOR EACH ROW EXECUTE FUNCTION protect_posted_production();
CREATE FUNCTION protect_production_lot_metadata() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
    IF (to_jsonb(NEW)-'remaining_quantity'-'blocked') IS DISTINCT FROM (to_jsonb(OLD)-'remaining_quantity'-'blocked')
        THEN RAISE EXCEPTION 'Production lot identity, yield and expiry are immutable'; END IF; RETURN NEW;
END; $$;
CREATE TRIGGER lot_metadata_immutable BEFORE UPDATE ON production_lots FOR EACH ROW EXECUTE FUNCTION protect_production_lot_metadata();
