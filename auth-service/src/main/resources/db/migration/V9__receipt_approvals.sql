CREATE TABLE receipt_pin_attempts (
    tenant_id UUID NOT NULL, approver_id UUID NOT NULL, failures INT NOT NULL DEFAULT 0,
    locked_until TIMESTAMPTZ, PRIMARY KEY(tenant_id,approver_id)
);
CREATE TABLE receipt_approvals (
    request_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL,
    action_type VARCHAR(32) NOT NULL CHECK(action_type IN ('RECEIPT_PRICE_VARIANCE','RECEIPT_ADJUST')),
    target_id UUID NOT NULL, fingerprint VARCHAR(64) NOT NULL, requested_by UUID NOT NULL,
    approved_by UUID NOT NULL, reason VARCHAR(500) NOT NULL, status VARCHAR(10) NOT NULL DEFAULT 'APPROVED',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP + INTERVAL '5 minutes'
);
ALTER TABLE receipt_pin_attempts ENABLE ROW LEVEL SECURITY;
ALTER TABLE receipt_pin_attempts FORCE ROW LEVEL SECURITY;
CREATE POLICY receipt_attempt_tenant ON receipt_pin_attempts USING(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid) WITH CHECK(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid);
ALTER TABLE receipt_approvals ENABLE ROW LEVEL SECURITY;
ALTER TABLE receipt_approvals FORCE ROW LEVEL SECURITY;
CREATE POLICY receipt_approval_scope ON receipt_approvals USING(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid) WITH CHECK(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid);
