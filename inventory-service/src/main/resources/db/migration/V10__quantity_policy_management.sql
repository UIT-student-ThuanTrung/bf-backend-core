-- US-18 management only. No policy seed, assignment, source activation or stock effect.
-- Serialize installation/backfill with movement writers; all changes commit together.
LOCK TABLE stock_movements IN SHARE ROW EXCLUSIVE MODE;

CREATE TABLE inventory_ingredient_stock_history (
    tenant_id UUID NOT NULL,
    ingredient_id UUID NOT NULL,
    PRIMARY KEY (tenant_id, ingredient_id),
    FOREIGN KEY (tenant_id, ingredient_id) REFERENCES ingredients(tenant_id, ingredient_id)
);
INSERT INTO inventory_ingredient_stock_history
SELECT DISTINCT tenant_id,ingredient_id FROM stock_movements;

CREATE FUNCTION remember_ingredient_stock_history() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    -- Same parent lock as approval; includes movements from every branch.
    PERFORM 1 FROM ingredients WHERE tenant_id=NEW.tenant_id AND ingredient_id=NEW.ingredient_id FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'Ingredient outside scope'; END IF;
    INSERT INTO inventory_ingredient_stock_history VALUES(NEW.tenant_id,NEW.ingredient_id) ON CONFLICT DO NOTHING;
    RETURN NEW;
END; $$;
CREATE TRIGGER remember_stock_history BEFORE INSERT ON stock_movements
FOR EACH ROW EXECUTE FUNCTION remember_ingredient_stock_history();
CREATE TRIGGER immutable_stock_history BEFORE UPDATE OR DELETE ON inventory_ingredient_stock_history
FOR EACH ROW EXECUTE FUNCTION reject_inventory_history_change();

CREATE TABLE inventory_quantity_policy_cursors (
    tenant_id UUID NOT NULL, ingredient_id UUID NOT NULL,
    revision BIGINT NOT NULL CHECK(revision>0),
    PRIMARY KEY(tenant_id,ingredient_id),
    FOREIGN KEY(tenant_id,ingredient_id) REFERENCES ingredients(tenant_id,ingredient_id)
);
CREATE TABLE inventory_quantity_policy_proposals (
    tenant_id UUID NOT NULL, branch_id UUID NOT NULL, proposal_id UUID NOT NULL,
    ingredient_id UUID NOT NULL, policy_revision BIGINT NOT NULL CHECK(policy_revision>0),
    stock_unit VARCHAR(10) NOT NULL CHECK(btrim(stock_unit)<>''),
    quantum_num TEXT NOT NULL CHECK(quantum_num ~ '^[1-9][0-9]{0,11}$'),
    quantum_den TEXT NOT NULL CHECK(quantum_den ~ '^[1-9][0-9]{0,3}$'),
    quantum_milli BIGINT NOT NULL CHECK(quantum_milli BETWEEN 1 AND 999999999999),
    rounding_mode VARCHAR(20) NOT NULL CHECK(rounding_mode='HALF_UP'),
    usage_rule VARCHAR(30) NOT NULL CHECK(usage_rule IN ('DIVISIBLE','WHOLE_STOCK_UNIT')),
    effective_from TIMESTAMPTZ NOT NULL, proposed_by UUID NOT NULL,
    reason VARCHAR(500) NOT NULL CHECK(btrim(reason)<>''),
    content_hash CHAR(64) NOT NULL CHECK(content_hash ~ '^[0-9a-f]{64}$'),
    status VARCHAR(20) NOT NULL DEFAULT 'DRAFT' CHECK(status IN ('DRAFT','SUBMITTED','APPROVED')),
    version BIGINT NOT NULL DEFAULT 0 CHECK(version BETWEEN 0 AND 2),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY(tenant_id,branch_id,proposal_id),
    UNIQUE(tenant_id,ingredient_id,policy_revision),
    UNIQUE(tenant_id,branch_id,proposal_id,ingredient_id,policy_revision),
    FOREIGN KEY(tenant_id,ingredient_id) REFERENCES ingredients(tenant_id,ingredient_id),
    CHECK(quantum_num::numeric*1000=quantum_den::numeric*quantum_milli),
    CHECK(mod(1000,quantum_den::numeric)=0),
    CHECK(gcd(quantum_num::numeric,quantum_den::numeric)=1),
    CHECK(usage_rule<>'WHOLE_STOCK_UNIT' OR mod(quantum_milli,1000)=0),
    CHECK((status='DRAFT' AND version=0) OR (status='SUBMITTED' AND version=1) OR (status='APPROVED' AND version=2))
);
CREATE TABLE inventory_quantity_policy_definitions (
    tenant_id UUID NOT NULL, ingredient_id UUID NOT NULL, policy_revision BIGINT NOT NULL,
    branch_id UUID NOT NULL, proposal_id UUID NOT NULL, approved_by UUID NOT NULL,
    approval_reason VARCHAR(500) NOT NULL CHECK(btrim(approval_reason)<>''),
    approved_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY(tenant_id,ingredient_id,policy_revision),
    UNIQUE(tenant_id,branch_id,proposal_id),
    FOREIGN KEY(tenant_id,branch_id,proposal_id,ingredient_id,policy_revision)
      REFERENCES inventory_quantity_policy_proposals(tenant_id,branch_id,proposal_id,ingredient_id,policy_revision)
);
CREATE TABLE inventory_quantity_policy_audit (
    tenant_id UUID NOT NULL, branch_id UUID NOT NULL, proposal_id UUID NOT NULL,
    version BIGINT NOT NULL, actor_id UUID NOT NULL,
    action VARCHAR(20) NOT NULL CHECK(action IN ('CREATE','SUBMIT','APPROVE')),
    reason VARCHAR(500) NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY(tenant_id,branch_id,proposal_id,version),
    FOREIGN KEY(tenant_id,branch_id,proposal_id) REFERENCES inventory_quantity_policy_proposals(tenant_id,branch_id,proposal_id)
);
CREATE TABLE inventory_quantity_policy_operations (
    tenant_id UUID NOT NULL, branch_id UUID NOT NULL, operation_key VARCHAR(100) NOT NULL,
    request_hash CHAR(64) NOT NULL CHECK(request_hash ~ '^[0-9a-f]{64}$'),
    response_json TEXT NOT NULL,
    PRIMARY KEY(tenant_id,branch_id,operation_key)
);
CREATE INDEX quantity_policy_proposals_ingredient_idx ON inventory_quantity_policy_proposals(tenant_id,ingredient_id,policy_revision);

CREATE FUNCTION guard_quantity_policy_proposal() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Policy proposals are retained'; END IF;
    IF (to_jsonb(NEW)-'status'-'version') IS DISTINCT FROM (to_jsonb(OLD)-'status'-'version')
       OR NOT ((OLD.status='DRAFT' AND NEW.status='SUBMITTED' AND NEW.version=1)
            OR (OLD.status='SUBMITTED' AND NEW.status='APPROVED' AND NEW.version=2))
    THEN RAISE EXCEPTION 'Policy content is immutable; invalid transition'; END IF;
    IF NEW.status='APPROVED' AND NOT EXISTS(SELECT 1 FROM inventory_quantity_policy_definitions
      WHERE tenant_id=NEW.tenant_id AND ingredient_id=NEW.ingredient_id AND policy_revision=NEW.policy_revision)
    THEN RAISE EXCEPTION 'Approval evidence required'; END IF;
    RETURN NEW;
END; $$;
CREATE TRIGGER guard_quantity_policy_proposal BEFORE UPDATE OR DELETE ON inventory_quantity_policy_proposals
FOR EACH ROW EXECUTE FUNCTION guard_quantity_policy_proposal();

CREATE FUNCTION guard_quantity_policy_approval() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE maker UUID; state TEXT;
BEGIN
    PERFORM 1 FROM ingredients WHERE tenant_id=NEW.tenant_id AND ingredient_id=NEW.ingredient_id FOR UPDATE;
    SELECT proposed_by,status INTO maker,state FROM inventory_quantity_policy_proposals
      WHERE tenant_id=NEW.tenant_id AND branch_id=NEW.branch_id AND proposal_id=NEW.proposal_id;
    IF state IS DISTINCT FROM 'SUBMITTED' THEN RAISE EXCEPTION 'Submitted policy required'; END IF;
    IF maker=NEW.approved_by AND (
        EXISTS(SELECT 1 FROM inventory_ingredient_stock_history WHERE tenant_id=NEW.tenant_id AND ingredient_id=NEW.ingredient_id)
        OR EXISTS(SELECT 1 FROM inventory_quantity_policy_definitions WHERE tenant_id=NEW.tenant_id AND ingredient_id=NEW.ingredient_id)
    ) THEN RAISE EXCEPTION 'Independent approver required'; END IF;
    RETURN NEW;
END; $$;
CREATE TRIGGER guard_quantity_policy_approval BEFORE INSERT ON inventory_quantity_policy_definitions
FOR EACH ROW EXECUTE FUNCTION guard_quantity_policy_approval();

CREATE FUNCTION guard_quantity_policy_cursor() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Policy cursor is retained'; END IF;
    IF TG_OP='INSERT' THEN
        IF NEW.revision<>1 THEN RAISE EXCEPTION 'Policy cursor must start at one'; END IF;
    ELSIF NEW.tenant_id<>OLD.tenant_id OR NEW.ingredient_id<>OLD.ingredient_id OR NEW.revision<>OLD.revision+1 THEN
        RAISE EXCEPTION 'Policy cursor must advance exactly once';
    END IF;
    RETURN NEW;
END; $$;
CREATE TRIGGER guard_quantity_policy_cursor BEFORE INSERT OR UPDATE OR DELETE ON inventory_quantity_policy_cursors
FOR EACH ROW EXECUTE FUNCTION guard_quantity_policy_cursor();

DO $$ DECLARE tab TEXT; BEGIN
    FOREACH tab IN ARRAY ARRAY['inventory_ingredient_stock_history','inventory_quantity_policy_cursors',
      'inventory_quantity_policy_proposals','inventory_quantity_policy_definitions','inventory_quantity_policy_audit','inventory_quantity_policy_operations'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',tab);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',tab);
        EXECUTE format('CREATE POLICY tenant_isolation ON %I USING (tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid) WITH CHECK (tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid)',tab);
    END LOOP;
    FOREACH tab IN ARRAY ARRAY['inventory_quantity_policy_proposals','inventory_quantity_policy_audit','inventory_quantity_policy_operations'] LOOP
        EXECUTE format('CREATE POLICY branch_isolation ON %I AS RESTRICTIVE USING (branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid) WITH CHECK (branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid)',tab);
    END LOOP;
    FOREACH tab IN ARRAY ARRAY['inventory_quantity_policy_definitions','inventory_quantity_policy_audit','inventory_quantity_policy_operations'] LOOP
        EXECUTE format('CREATE TRIGGER immutable_policy_history BEFORE UPDATE OR DELETE ON %I FOR EACH ROW EXECUTE FUNCTION reject_inventory_history_change()',tab);
    END LOOP;
END; $$;
