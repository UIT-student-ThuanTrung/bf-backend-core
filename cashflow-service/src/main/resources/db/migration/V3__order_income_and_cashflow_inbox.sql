ALTER TABLE cashbook_entries DROP CONSTRAINT IF EXISTS cashbook_entries_source_type_check;
ALTER TABLE cashbook_entries ADD CONSTRAINT cashbook_entries_source_type_check CHECK (source_type IN ('RECEIPT_PAYMENT', 'ORDER_PAYMENT'));

ALTER TABLE cashbook_entries DROP CONSTRAINT IF EXISTS cashbook_entries_direction_check;
ALTER TABLE cashbook_entries ADD CONSTRAINT cashbook_entries_direction_check CHECK (direction IN ('IN', 'OUT'));

ALTER TABLE cashbook_entries ADD COLUMN IF NOT EXISTS shift_id UUID;

CREATE TABLE IF NOT EXISTS cashflow_inbox (
    event_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    source_type VARCHAR(24) NOT NULL,
    source_id UUID NOT NULL,
    payload JSONB NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (tenant_id, event_id)
);

ALTER TABLE cashflow_inbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE cashflow_inbox FORCE ROW LEVEL SECURITY;
CREATE POLICY cashflow_inbox_scope ON cashflow_inbox
    USING (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid AND
           branch_id = nullif(current_setting('app.branch_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid AND
                branch_id = nullif(current_setting('app.branch_id', true), '')::uuid);
