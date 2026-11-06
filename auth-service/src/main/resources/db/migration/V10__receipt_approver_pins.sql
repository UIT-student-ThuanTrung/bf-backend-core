CREATE TABLE receipt_approver_pins (
    tenant_id UUID NOT NULL, user_id UUID NOT NULL, pin_hash VARCHAR(255) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY(tenant_id,user_id)
);
ALTER TABLE receipt_approver_pins ENABLE ROW LEVEL SECURITY;
ALTER TABLE receipt_approver_pins FORCE ROW LEVEL SECURITY;
CREATE POLICY approver_pin_tenant ON receipt_approver_pins USING(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid) WITH CHECK(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid);
