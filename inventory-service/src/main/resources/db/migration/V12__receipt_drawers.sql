-- Admission mirror is populated only by Cashflow. Inventory serializes admissions
-- and confirmations through its existing branch transaction lock.
CREATE TABLE inventory_receipt_drawers (
    tenant_id UUID NOT NULL, branch_id UUID NOT NULL, shift_id UUID NOT NULL,
    label VARCHAR(80) NOT NULL CHECK (btrim(label) <> ''),
    phase VARCHAR(12) NOT NULL CHECK (phase IN ('PREPARING','OPEN','FROZEN','LOCKED')),
    PRIMARY KEY (tenant_id,branch_id,shift_id)
);
ALTER TABLE inventory_receipt_drawers ENABLE ROW LEVEL SECURITY;
ALTER TABLE inventory_receipt_drawers FORCE ROW LEVEL SECURITY;
CREATE POLICY drawer_scope ON inventory_receipt_drawers
    USING (tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid
       AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid)
    WITH CHECK (tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid
       AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid);
ALTER TABLE inventory_receipt_outbox ADD COLUMN shift_id UUID;
ALTER TABLE inventory_receipt_outbox ADD CONSTRAINT receipt_drawer_scope
    FOREIGN KEY (tenant_id,branch_id,shift_id) REFERENCES inventory_receipt_drawers(tenant_id,branch_id,shift_id);
ALTER TABLE inventory_receipt_outbox ADD CONSTRAINT receipt_drawer_cash CHECK (shift_id IS NULL OR fund='CASH');
CREATE FUNCTION protect_expense_identity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF ROW(OLD.tenant_id,OLD.branch_id,OLD.receipt_id,OLD.event_id,OLD.amount,OLD.fund,OLD.shift_id)
        IS DISTINCT FROM ROW(NEW.tenant_id,NEW.branch_id,NEW.receipt_id,NEW.event_id,NEW.amount,NEW.fund,NEW.shift_id)
    THEN RAISE EXCEPTION 'Receipt expense identity is immutable'; END IF;
    RETURN NEW;
END; $$;
CREATE TRIGGER receipt_expense_identity BEFORE UPDATE ON inventory_receipt_outbox
    FOR EACH ROW EXECUTE FUNCTION protect_expense_identity();
