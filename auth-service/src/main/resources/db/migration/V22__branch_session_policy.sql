CREATE TABLE branch_session_policy (
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    idle_minutes INTEGER NOT NULL CHECK (idle_minutes > 0),
    keep_kds BOOLEAN NOT NULL,
    changed_by UUID NOT NULL,
    changed_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id, branch_id)
);
ALTER TABLE branch_session_policy ENABLE ROW LEVEL SECURITY;
ALTER TABLE branch_session_policy FORCE ROW LEVEL SECURITY;
CREATE POLICY session_branch ON branch_session_policy
    USING (tenant_id = nullif(current_setting('app.tenant_id',true),'')::uuid
       AND branch_id = nullif(current_setting('app.branch_id',true),'')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id',true),'')::uuid
       AND branch_id = nullif(current_setting('app.branch_id',true),'')::uuid);
