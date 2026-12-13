-- Append-only configuration. A missing branch policy is not a zero threshold.
CREATE TABLE shift_policy_revisions (
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    revision UUID PRIMARY KEY,
    previous_revision UUID,
    blind BOOLEAN NOT NULL,
    threshold NUMERIC NOT NULL CHECK (threshold >= 0 AND threshold < 'Infinity'::numeric AND scale(threshold) = 0),
    configured_by UUID NOT NULL,
    configured_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, branch_id, revision),
    UNIQUE NULLS NOT DISTINCT (tenant_id, branch_id, previous_revision),
    FOREIGN KEY (tenant_id, branch_id, previous_revision)
        REFERENCES shift_policy_revisions(tenant_id, branch_id, revision),
    CHECK (revision IS DISTINCT FROM previous_revision)
);
ALTER TABLE shift_policy_revisions ENABLE ROW LEVEL SECURITY;
ALTER TABLE shift_policy_revisions FORCE ROW LEVEL SECURITY;
CREATE POLICY shift_policy_scope ON shift_policy_revisions
    USING (tenant_id = nullif(current_setting('app.tenant_id', true),'')::uuid
       AND branch_id = nullif(current_setting('app.branch_id', true),'')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true),'')::uuid
       AND branch_id = nullif(current_setting('app.branch_id', true),'')::uuid);
CREATE TRIGGER immutable_shift_policy BEFORE UPDATE OR DELETE ON shift_policy_revisions
    FOR EACH ROW EXECUTE FUNCTION reject_cashbook_change();
