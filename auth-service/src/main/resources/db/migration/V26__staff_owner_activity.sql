CREATE TABLE staff_activity (
    event_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    actor_id UUID NOT NULL,
    staff_id UUID NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    action VARCHAR(24) NOT NULL CHECK (action IN ('STAFF_CREATE','STAFF_BRANCH','STAFF_UNLOCK')),
    previous_value VARCHAR(40), new_value VARCHAR(40)
);
CREATE INDEX staff_activity_tenant_scope_idx ON staff_activity (tenant_id, branch_id, occurred_at);
ALTER TABLE staff_activity ENABLE ROW LEVEL SECURITY;
ALTER TABLE staff_activity FORCE ROW LEVEL SECURITY;
CREATE POLICY staff_activity_scope ON staff_activity
    USING (tenant_id = nullif(current_setting('app.tenant_id',true),'')::uuid
        AND branch_id = nullif(current_setting('app.branch_id',true),'')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id',true),'')::uuid
        AND branch_id = nullif(current_setting('app.branch_id',true),'')::uuid);
CREATE TRIGGER staff_activity_immutable BEFORE UPDATE OR DELETE ON staff_activity
    FOR EACH ROW EXECUTE FUNCTION immutable_role_permission();
REVOKE ALL ON staff_activity FROM PUBLIC;
