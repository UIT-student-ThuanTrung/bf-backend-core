CREATE TABLE auth_takeaway_policies (
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    branch_id UUID NOT NULL REFERENCES branches(id),
    revision UUID NOT NULL,
    updated_by UUID NOT NULL REFERENCES users(id),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    enabled BOOLEAN NOT NULL,
    timezone VARCHAR(128) NOT NULL,
    day_start TIME NOT NULL,
    queue_start BIGINT NOT NULL CHECK (queue_start >= 1),
    queue_limit BIGINT NOT NULL CHECK (queue_limit BETWEEN queue_start AND 9999999999),
    valid_from TIMESTAMPTZ NOT NULL,
    valid_until TIMESTAMPTZ NOT NULL CHECK (valid_until > valid_from),
    contact_days INTEGER CHECK (contact_days BETWEEN 1 AND 7),
    PRIMARY KEY (tenant_id,branch_id)
);
ALTER TABLE auth_takeaway_policies ENABLE ROW LEVEL SECURITY;
ALTER TABLE auth_takeaway_policies FORCE ROW LEVEL SECURITY;
CREATE POLICY auth_takeaway_policy_scope ON auth_takeaway_policies
    USING (tenant_id = nullif(current_setting('app.tenant_id',true),'')::uuid
       AND branch_id = nullif(current_setting('app.branch_id',true),'')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id',true),'')::uuid
       AND branch_id = nullif(current_setting('app.branch_id',true),'')::uuid);
