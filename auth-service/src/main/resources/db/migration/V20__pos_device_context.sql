-- Approved Batch6 D02. Add logical POS registrations and credential metadata only.
-- No backfill, new account/role grants, financial policy defaults or access expiry extension.
CREATE TABLE auth_pos_devices (
    device_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES tenants(id), branch_id UUID NOT NULL REFERENCES branches(id),
    operation_id UUID NOT NULL, label VARCHAR(80) NOT NULL CHECK(btrim(label)<>''),
    registered_by UUID NOT NULL REFERENCES users(id), registered_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    revoked_by UUID REFERENCES users(id), revoked_at TIMESTAMPTZ,
    UNIQUE(tenant_id,operation_id), UNIQUE(tenant_id,branch_id,device_id),
    CHECK((revoked_by IS NULL)=(revoked_at IS NULL))
);
ALTER TABLE auth_pos_devices ENABLE ROW LEVEL SECURITY;
ALTER TABLE auth_pos_devices FORCE ROW LEVEL SECURITY;
CREATE POLICY auth_pos_device_scope ON auth_pos_devices
    USING(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid
      AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid)
    WITH CHECK(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid
      AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid);
-- Credential metadata is accessed only by the Auth authority, like staff_refresh_access_tokens.
CREATE TABLE auth_pos_bindings (
    binding_id UUID PRIMARY KEY, token_key VARCHAR(64) NOT NULL UNIQUE CHECK(token_key ~ '^[a-f0-9]{64}$'),
    session_id UUID UNIQUE REFERENCES staff_refresh_sessions(id), user_id UUID NOT NULL REFERENCES users(id),
    tenant_id UUID NOT NULL, branch_id UUID NOT NULL, device_id UUID NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY(tenant_id,branch_id,device_id) REFERENCES auth_pos_devices(tenant_id,branch_id,device_id)
);
CREATE TABLE auth_pos_device_audit (
    event_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, tenant_id UUID NOT NULL,branch_id UUID NOT NULL,
    device_id UUID NOT NULL,actor_id UUID NOT NULL REFERENCES users(id),
    action VARCHAR(10) NOT NULL CHECK(action IN ('REGISTER','BIND','REVOKE')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY(tenant_id,branch_id,device_id) REFERENCES auth_pos_devices(tenant_id,branch_id,device_id)
);
CREATE FUNCTION reject_pos_credential_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'POS credential history is immutable'; END; $$;
CREATE TRIGGER pos_binding_immutable BEFORE UPDATE OR DELETE ON auth_pos_bindings
    FOR EACH ROW EXECUTE FUNCTION reject_pos_credential_change();
CREATE TRIGGER pos_device_audit_immutable BEFORE UPDATE OR DELETE ON auth_pos_device_audit
    FOR EACH ROW EXECUTE FUNCTION reject_pos_credential_change();
REVOKE ALL ON auth_pos_bindings,auth_pos_device_audit FROM PUBLIC;
