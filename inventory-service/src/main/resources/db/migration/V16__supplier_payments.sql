CREATE TABLE inventory_supplier_payments (
    payment_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL,
    supplier_id UUID NOT NULL, actor_id UUID NOT NULL, request_id UUID NOT NULL,
    UNIQUE (tenant_id,branch_id,request_id),
    UNIQUE (tenant_id,branch_id,payment_id),
    FOREIGN KEY (tenant_id,supplier_id) REFERENCES inventory_suppliers(tenant_id,supplier_id)
);
CREATE TABLE inventory_payment_allocations (
    tenant_id UUID NOT NULL, branch_id UUID NOT NULL, payment_id UUID NOT NULL,
    receipt_id UUID NOT NULL REFERENCES inventory_supplier_debts(receipt_id),
    amount NUMERIC(14,0) NOT NULL CHECK (amount>0),
    PRIMARY KEY (payment_id,receipt_id),
    FOREIGN KEY (tenant_id,branch_id,payment_id)
        REFERENCES inventory_supplier_payments(tenant_id,branch_id,payment_id)
);
DO $$ DECLARE tab TEXT; BEGIN
    FOREACH tab IN ARRAY ARRAY['inventory_supplier_payments','inventory_payment_allocations'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',tab);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',tab);
        EXECUTE format('CREATE POLICY payment_scope ON %I USING
            (tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid
             AND branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid)',tab);
    END LOOP;
END; $$;

ALTER TABLE inventory_receipt_outbox
    ALTER COLUMN receipt_id DROP NOT NULL,
    ADD COLUMN payment_id UUID UNIQUE,
    ADD CONSTRAINT one_expense_document CHECK (num_nonnulls(receipt_id,payment_id)=1),
    ADD FOREIGN KEY (tenant_id,branch_id,payment_id)
        REFERENCES inventory_supplier_payments(tenant_id,branch_id,payment_id);
CREATE FUNCTION protect_payment_reference() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.payment_id IS DISTINCT FROM NEW.payment_id THEN
        RAISE EXCEPTION 'Payment reference is immutable';
    END IF;
    RETURN NEW;
END; $$;
CREATE TRIGGER immutable_payment_reference BEFORE UPDATE ON inventory_receipt_outbox
    FOR EACH ROW EXECUTE FUNCTION protect_payment_reference();
