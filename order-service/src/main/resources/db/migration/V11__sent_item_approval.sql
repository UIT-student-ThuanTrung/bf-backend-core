CREATE TABLE order_item_approvals (
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    approval_id uuid NOT NULL,
    order_id uuid NOT NULL,
    version integer NOT NULL,
    item_id uuid NOT NULL,
    device_id uuid NOT NULL,
    requester_id uuid NOT NULL,
    approver_id uuid NOT NULL CHECK (approver_id <> requester_id),
    reason_code varchar(32) NOT NULL CHECK (reason_code IN
        ('CUSTOMER_CHANGED_MIND','INPUT_ERROR','OUT_OF_STOCK','PREPARATION_ERROR','OTHER')),
    fingerprint varchar(64) NOT NULL CHECK (fingerprint ~ '^[0-9a-f]{64}$'),
    approved_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id,branch_id,approval_id)
);

CREATE TABLE order_item_approval_uses (
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    approval_id uuid NOT NULL,
    consumed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id,branch_id,approval_id),
    FOREIGN KEY (tenant_id,branch_id,approval_id)
        REFERENCES order_item_approvals(tenant_id,branch_id,approval_id)
);

DO $$
DECLARE relation text;
BEGIN
    FOREACH relation IN ARRAY ARRAY['order_item_approvals','order_item_approval_uses'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', relation);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', relation);
        EXECUTE format('CREATE POLICY order_scope ON %I USING (
            tenant_id = nullif(current_setting(''app.tenant_id'', true), '''')::uuid AND
            branch_id = nullif(current_setting(''app.branch_id'', true), '''')::uuid)
            WITH CHECK (
            tenant_id = nullif(current_setting(''app.tenant_id'', true), '''')::uuid AND
            branch_id = nullif(current_setting(''app.branch_id'', true), '''')::uuid)', relation);
    END LOOP;
END $$;
