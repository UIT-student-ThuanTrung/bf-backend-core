CREATE OR REPLACE FUNCTION auth_touch_tenant_access_state() RETURNS trigger LANGUAGE plpgsql SET search_path FROM CURRENT SET bf.revision_tenant = '' AS $$
BEGIN
 PERFORM set_config('bf.revision_tenant', NEW.id::text, true);
 IF TG_OP = 'INSERT' THEN
  INSERT INTO auth_access_tenant_state(tenant_id) VALUES (NEW.id) ON CONFLICT DO NOTHING;
 ELSIF OLD.status IS DISTINCT FROM NEW.status THEN
  INSERT INTO auth_access_tenant_state(tenant_id,revision) VALUES (NEW.id,1)
  ON CONFLICT (tenant_id) DO UPDATE SET revision=auth_access_tenant_state.revision+1;
 END IF;
 RETURN NEW;
END $$;

ALTER TABLE auth_access_tenant_state ENABLE ROW LEVEL SECURITY;
ALTER TABLE auth_access_tenant_state FORCE ROW LEVEL SECURITY;
CREATE POLICY revision_scope ON auth_access_tenant_state USING (
    tenant_id = NULLIF(current_setting('bf.revision_tenant',true),'')::uuid
);

ALTER TABLE tenant_support_access_logs ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_support_access_logs FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_sessions ON tenant_support_access_logs FOR SELECT USING (
    tenant_id = NULLIF(current_setting('bf.support_tenant',true),'')::uuid
);
CREATE POLICY grant_session ON tenant_support_access_logs FOR INSERT WITH CHECK (
    tenant_id = NULLIF(current_setting('bf.support_tenant',true),'')::uuid
);
CREATE POLICY current_session ON tenant_support_access_logs FOR SELECT USING (
    id = NULLIF(current_setting('bf.support_session',true),'')::uuid
    AND (NULLIF(current_setting('bf.support_tenant',true),'') IS NULL
         OR tenant_id = NULLIF(current_setting('bf.support_tenant',true),'')::uuid)
);
CREATE POLICY revoke_session ON tenant_support_access_logs FOR UPDATE USING (
    id = NULLIF(current_setting('bf.support_session',true),'')::uuid
    AND (NULLIF(current_setting('bf.support_tenant',true),'') IS NULL
         OR tenant_id = NULLIF(current_setting('bf.support_tenant',true),'')::uuid)
);
