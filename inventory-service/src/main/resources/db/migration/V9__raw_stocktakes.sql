CREATE TABLE inventory_only_certifications (
    tenant_id UUID NOT NULL, branch_id UUID NOT NULL, reference VARCHAR(500) NOT NULL CHECK(btrim(reference)<>''),
    certified_by UUID NOT NULL, certified_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY(tenant_id,branch_id)
);
CREATE TABLE inventory_stocktakes (
    stocktake_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL,
    scope VARCHAR(5) NOT NULL CHECK(scope IN ('ALL','GROUP')), group_name VARCHAR(60),
    status VARCHAR(10) NOT NULL DEFAULT 'OPEN' CHECK(status IN ('OPEN','SUBMITTED','APPROVED','CANCELLED')),
    active_round_id UUID NOT NULL, version BIGINT NOT NULL DEFAULT 0,
    started_by UUID NOT NULL, approved_by UUID, created_at TIMESTAMPTZ NOT NULL DEFAULT now(), approved_at TIMESTAMPTZ,
    UNIQUE(tenant_id,branch_id,stocktake_id), CHECK((scope='ALL' AND group_name IS NULL) OR (scope='GROUP' AND btrim(group_name)<>'' AND group_name IS NOT NULL))
);
CREATE TABLE inventory_stocktake_rounds (
    round_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL, stocktake_id UUID NOT NULL,
    snapshot_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(), local_revision BIGINT NOT NULL,
    certification_reference VARCHAR(500) NOT NULL, reason VARCHAR(500),
    UNIQUE(tenant_id,branch_id,round_id),
    FOREIGN KEY(tenant_id,branch_id,stocktake_id) REFERENCES inventory_stocktakes(tenant_id,branch_id,stocktake_id)
);
ALTER TABLE inventory_stocktakes ADD FOREIGN KEY(tenant_id,branch_id,active_round_id)
    REFERENCES inventory_stocktake_rounds(tenant_id,branch_id,round_id) DEFERRABLE INITIALLY DEFERRED;
CREATE TABLE inventory_stocktake_details (
    detail_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL, round_id UUID NOT NULL,
    ingredient_id UUID NOT NULL, name VARCHAR(120) NOT NULL, base_unit VARCHAR(10) NOT NULL, units TEXT NOT NULL,
    system_qty NUMERIC(12,3) NOT NULL, snapshot_cost NUMERIC(14,2),
    counted_qty NUMERIC(12,3) CHECK(counted_qty>=0), reason_code VARCHAR(20), count_parts TEXT NOT NULL DEFAULT '[]',
    UNIQUE(tenant_id,branch_id,detail_id), UNIQUE(tenant_id,detail_id), UNIQUE(tenant_id,branch_id,round_id,ingredient_id),
    CHECK(reason_code IS NULL OR reason_code IN ('PREP_LOSS','SPOILAGE','COUNT_ERROR','UNKNOWN')),
    FOREIGN KEY(tenant_id,branch_id,round_id) REFERENCES inventory_stocktake_rounds(tenant_id,branch_id,round_id),
    FOREIGN KEY(tenant_id,ingredient_id) REFERENCES ingredients(tenant_id,ingredient_id)
);
CREATE TABLE inventory_stocktake_claims (
    tenant_id UUID NOT NULL, branch_id UUID NOT NULL, ingredient_id UUID NOT NULL, stocktake_id UUID NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE, PRIMARY KEY(tenant_id,branch_id,ingredient_id,stocktake_id),
    FOREIGN KEY(tenant_id,branch_id,stocktake_id) REFERENCES inventory_stocktakes(tenant_id,branch_id,stocktake_id),
    FOREIGN KEY(tenant_id,ingredient_id) REFERENCES ingredients(tenant_id,ingredient_id)
);
CREATE UNIQUE INDEX one_active_raw_stocktake ON inventory_stocktake_claims(tenant_id,branch_id,ingredient_id) WHERE active;
CREATE TABLE inventory_stocktake_audit (
    audit_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL, stocktake_id UUID NOT NULL,
    round_id UUID NOT NULL, action VARCHAR(20) NOT NULL, actor_id UUID NOT NULL, detail_id UUID,
    payload TEXT NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY(tenant_id,branch_id,stocktake_id) REFERENCES inventory_stocktakes(tenant_id,branch_id,stocktake_id)
);
CREATE TABLE inventory_stocktake_operations (
    tenant_id UUID NOT NULL, branch_id UUID NOT NULL, operation_key UUID NOT NULL, action VARCHAR(20) NOT NULL,
    fingerprint VARCHAR(64) NOT NULL, response TEXT NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY(tenant_id,branch_id,operation_key)
);
CREATE TABLE inventory_stocktake_adjustments (
    adjustment_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL, detail_id UUID NOT NULL,
    quantity NUMERIC(12,3) NOT NULL CHECK(quantity<>0), unit_cost NUMERIC(14,2) NOT NULL CHECK(unit_cost>=0),
    UNIQUE(tenant_id,adjustment_id), UNIQUE(tenant_id,branch_id,detail_id),
    FOREIGN KEY(tenant_id,branch_id,detail_id) REFERENCES inventory_stocktake_details(tenant_id,branch_id,detail_id)
);

ALTER TABLE stock_movements DROP CONSTRAINT stock_movements_reason_check;
ALTER TABLE stock_movements ADD CHECK(reason IN ('RECEIPT','RECEIPT_VOID','PRODUCTION','PRODUCTION_VOID','SALE','WASTE','STOCKTAKE_ADJUST'));
ALTER TABLE stock_movements DROP CONSTRAINT stock_movements_ref_type_check;
ALTER TABLE stock_movements ADD CHECK(ref_type IN ('STOCK_RECEIPT','PURCHASE_RECEIPT_LINE','RECEIPT_REVERSAL_LINE','PROCESS_LINE','STOCKTAKE_DETAIL'));
ALTER TABLE stock_movements ADD COLUMN stocktake_detail_id UUID GENERATED ALWAYS AS(CASE WHEN ref_type='STOCKTAKE_DETAIL' THEN ref_id END) STORED;
ALTER TABLE stock_movements ADD FOREIGN KEY(tenant_id,stocktake_detail_id) REFERENCES inventory_stocktake_details(tenant_id,detail_id);

DO $$ DECLARE tab TEXT; BEGIN
    FOREACH tab IN ARRAY ARRAY['inventory_only_certifications','inventory_stocktakes','inventory_stocktake_rounds','inventory_stocktake_details','inventory_stocktake_claims','inventory_stocktake_audit','inventory_stocktake_operations','inventory_stocktake_adjustments'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',tab);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',tab);
        EXECUTE format('CREATE POLICY tenant_isolation ON %I USING(tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid) WITH CHECK(tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid)',tab);
        EXECUTE format('CREATE POLICY branch_isolation ON %I AS RESTRICTIVE USING(branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid) WITH CHECK(branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid)',tab);
    END LOOP;
    FOREACH tab IN ARRAY ARRAY['inventory_only_certifications','inventory_stocktake_rounds','inventory_stocktake_audit','inventory_stocktake_operations','inventory_stocktake_adjustments'] LOOP
        EXECUTE format('CREATE TRIGGER immutable_stocktake_history BEFORE UPDATE OR DELETE ON %I FOR EACH ROW EXECUTE FUNCTION reject_inventory_history_change()',tab);
    END LOOP;
END; $$;
CREATE FUNCTION protect_final_stocktake() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
    IF OLD.status IN ('APPROVED','CANCELLED') THEN RAISE EXCEPTION 'Final stocktake is immutable'; END IF;
    IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Stocktake history cannot be deleted'; END IF;
    RETURN NEW;
END; $$;
CREATE TRIGGER stocktake_final BEFORE UPDATE OR DELETE ON inventory_stocktakes FOR EACH ROW EXECUTE FUNCTION protect_final_stocktake();
CREATE FUNCTION protect_stocktake_detail() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
    IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Count history cannot be deleted'; END IF;
    IF NOT EXISTS(SELECT 1 FROM inventory_stocktakes s WHERE s.tenant_id=OLD.tenant_id AND s.branch_id=OLD.branch_id AND s.active_round_id=OLD.round_id AND s.status='OPEN')
        THEN RAISE EXCEPTION 'Only the open active round can be counted'; END IF;
    IF (to_jsonb(NEW)-'counted_qty'-'reason_code'-'count_parts') IS DISTINCT FROM (to_jsonb(OLD)-'counted_qty'-'reason_code'-'count_parts')
        THEN RAISE EXCEPTION 'Stocktake snapshot is immutable'; END IF;
    RETURN NEW;
END; $$;
CREATE TRIGGER stocktake_detail_guard BEFORE UPDATE OR DELETE ON inventory_stocktake_details FOR EACH ROW EXECUTE FUNCTION protect_stocktake_detail();
CREATE FUNCTION protect_stocktake_detail_insert() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
    IF NOT EXISTS(SELECT 1 FROM inventory_stocktakes s WHERE s.tenant_id=NEW.tenant_id AND s.branch_id=NEW.branch_id AND s.active_round_id=NEW.round_id AND s.status='OPEN')
        THEN RAISE EXCEPTION 'Cannot insert into a historical or finalized stocktake round'; END IF;
    RETURN NEW;
END; $$;
CREATE TRIGGER stocktake_detail_insert_guard BEFORE INSERT ON inventory_stocktake_details FOR EACH ROW EXECUTE FUNCTION protect_stocktake_detail_insert();

CREATE FUNCTION reject_certified_legacy_sale() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
    IF NEW.reason='SALE' AND EXISTS(SELECT 1 FROM inventory_only_certifications c WHERE c.tenant_id=NEW.tenant_id AND c.branch_id=NEW.branch_id)
        THEN RAISE EXCEPTION 'Legacy SALE requires certified source protocol cutover'; END IF;
    RETURN NEW;
END; $$;
CREATE TRIGGER certified_legacy_sale_guard BEFORE INSERT ON stock_movements FOR EACH ROW EXECUTE FUNCTION reject_certified_legacy_sale();

CREATE FUNCTION reject_production_before_stocktake() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
    IF NEW.ref_type='PROCESS_LINE' AND NEW.reason='PRODUCTION' AND EXISTS(
        SELECT 1 FROM inventory_processing_lines l
        JOIN inventory_processing_documents p ON p.tenant_id=l.tenant_id AND p.branch_id=l.branch_id AND p.document_id=l.document_id
        JOIN inventory_stocktake_details d ON d.tenant_id=l.tenant_id AND d.branch_id=l.branch_id AND d.ingredient_id=l.ingredient_id
        JOIN inventory_stocktake_rounds r ON r.tenant_id=d.tenant_id AND r.branch_id=d.branch_id AND r.round_id=d.round_id
        JOIN inventory_stocktakes s ON s.tenant_id=r.tenant_id AND s.branch_id=r.branch_id AND s.stocktake_id=r.stocktake_id
        WHERE l.tenant_id=NEW.tenant_id AND l.branch_id=NEW.branch_id AND l.line_id=NEW.ref_id
          AND s.status<>'CANCELLED' AND (s.active_round_id=r.round_id OR s.status='APPROVED') AND p.occurred_at<=r.snapshot_at
    ) THEN RAISE EXCEPTION 'Historical production crosses a stocktake cut; reconciliation required'; END IF;
    RETURN NEW;
END; $$;
CREATE TRIGGER production_stocktake_cut_guard BEFORE INSERT ON stock_movements FOR EACH ROW EXECUTE FUNCTION reject_production_before_stocktake();
