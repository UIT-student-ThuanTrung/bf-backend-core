CREATE TABLE order_shift_seals (
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    shift_id uuid NOT NULL,
    sealed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id, branch_id, shift_id)
);
ALTER TABLE order_shift_seals ENABLE ROW LEVEL SECURITY;
ALTER TABLE order_shift_seals FORCE ROW LEVEL SECURITY;
CREATE POLICY order_scope ON order_shift_seals
    USING (
        tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid AND
        branch_id = nullif(current_setting('app.branch_id', true), '')::uuid)
    WITH CHECK (
        tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid AND
        branch_id = nullif(current_setting('app.branch_id', true), '')::uuid);
