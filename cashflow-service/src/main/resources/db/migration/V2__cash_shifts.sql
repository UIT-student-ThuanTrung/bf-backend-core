CREATE TABLE cash_shifts (
    shift_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    opened_by UUID NOT NULL,
    opened_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    closed_by UUID,
    closed_at TIMESTAMPTZ,
    initial_balance NUMERIC(14,0) NOT NULL DEFAULT 0 CHECK(initial_balance >= 0),
    actual_cash_balance NUMERIC(14,0) CHECK(actual_cash_balance >= 0),
    status VARCHAR(20) NOT NULL DEFAULT 'OPEN' CHECK(status IN ('OPEN', 'CLOSED'))
);

CREATE INDEX idx_cash_shifts_tenant_branch ON cash_shifts (tenant_id, branch_id);
CREATE UNIQUE INDEX uk_open_shift_per_branch ON cash_shifts (tenant_id, branch_id) WHERE status = 'OPEN';

ALTER TABLE cash_shifts ENABLE ROW LEVEL SECURITY;
ALTER TABLE cash_shifts FORCE ROW LEVEL SECURITY;
CREATE POLICY cash_shifts_scope ON cash_shifts
    USING(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid)
    WITH CHECK(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid);
