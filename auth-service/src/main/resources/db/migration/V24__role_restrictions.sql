CREATE TABLE role_permission_changes (
    revision BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    actor_id UUID NOT NULL,
    changed_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    role_code VARCHAR(24) NOT NULL CHECK (role_code IN ('MANAGER','CASHIER','STOREKEEPER','KITCHEN')),
    permission VARCHAR(32) NOT NULL,
    previous_allowed BOOLEAN NOT NULL,
    allowed BOOLEAN NOT NULL CHECK (allowed <> previous_allowed)
);
CREATE INDEX role_permission_lookup ON role_permission_changes(tenant_id,role_code,permission,revision DESC);
ALTER TABLE role_permission_changes ENABLE ROW LEVEL SECURITY;
ALTER TABLE role_permission_changes FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_role_policy ON role_permission_changes
  USING (tenant_id = nullif(current_setting('app.tenant_id',true),'')::uuid)
  WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id',true),'')::uuid);
CREATE FUNCTION immutable_role_permission() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Role change history is immutable';
END $$;
CREATE TRIGGER immutable_role_permission BEFORE UPDATE OR DELETE ON role_permission_changes
  FOR EACH ROW EXECUTE FUNCTION immutable_role_permission();
