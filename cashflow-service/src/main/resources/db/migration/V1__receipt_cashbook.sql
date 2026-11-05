CREATE TABLE cashbook_entries (
    entry_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL,
    source_type VARCHAR(24) NOT NULL CHECK(source_type='RECEIPT_PAYMENT'), source_id UUID NOT NULL,
    event_id UUID NOT NULL, fund VARCHAR(4) NOT NULL CHECK(fund IN ('CASH','BANK')),
    direction VARCHAR(3) NOT NULL DEFAULT 'OUT' CHECK(direction='OUT'), amount NUMERIC(14,0) NOT NULL CHECK(amount>0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(tenant_id,source_type,source_id), UNIQUE(tenant_id,event_id)
);
ALTER TABLE cashbook_entries ENABLE ROW LEVEL SECURITY;
ALTER TABLE cashbook_entries FORCE ROW LEVEL SECURITY;
CREATE POLICY receipt_cashbook_scope ON cashbook_entries USING(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid) WITH CHECK(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid);
CREATE FUNCTION reject_cashbook_change() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'Cashbook is immutable'; END; $$;
CREATE TRIGGER immutable_cashbook BEFORE UPDATE OR DELETE ON cashbook_entries FOR EACH ROW EXECUTE FUNCTION reject_cashbook_change();
