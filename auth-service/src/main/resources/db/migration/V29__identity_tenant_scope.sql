ALTER TABLE branches ENABLE ROW LEVEL SECURITY;
ALTER TABLE branches FORCE ROW LEVEL SECURITY;
CREATE POLICY branch_tenant ON branches USING (
    tenant_id = NULLIF(current_setting('app.tenant_id',true),'')::uuid
);

ALTER TABLE user_roles ENABLE ROW LEVEL SECURITY;
ALTER TABLE user_roles FORCE ROW LEVEL SECURITY;
CREATE POLICY membership_tenant ON user_roles USING (
    tenant_id = NULLIF(current_setting('app.tenant_id',true),'')::uuid
);
-- Issuance and revocation must see all memberships of the exact subject, including
-- when checking whether any membership exists before falling back to role_code.
CREATE POLICY subject_memberships ON user_roles FOR SELECT USING (
    user_id = NULLIF(current_setting('bf.auth_subject',true),'')::uuid
);

ALTER TABLE users ENABLE ROW LEVEL SECURITY;
ALTER TABLE users FORCE ROW LEVEL SECURITY;
CREATE POLICY account_tenant ON users USING (
    tenant_id = NULLIF(current_setting('app.tenant_id',true),'')::uuid
);
CREATE POLICY selected_store_owner ON users FOR SELECT USING (
    role_code = 'OWNER' AND EXISTS (
        SELECT 1 FROM tenants t WHERE t.id = NULLIF(current_setting('app.tenant_id',true),'')::uuid
        AND t.owner_id = users.id)
);
CREATE POLICY account_subject ON users FOR SELECT USING (
    id = NULLIF(current_setting('bf.auth_subject',true),'')::uuid
);
CREATE POLICY subject_lock ON users FOR UPDATE USING (
    id = NULLIF(current_setting('bf.auth_subject',true),'')::uuid
);
CREATE POLICY sign_in ON users FOR SELECT USING (
    (role_code = 'OWNER' AND email = NULLIF(current_setting('bf.owner_email',true),''))
    OR (role_code = 'SUPER_ADMIN' AND tenant_id IS NULL AND
        NULLIF(current_setting('bf.admin_login',true),'') IN (email,username))
);
-- SELECT FOR UPDATE requires an UPDATE policy as well. Changes still require
-- a separately bound subject or the authenticated tenant.
CREATE POLICY sign_in_lock ON users FOR UPDATE USING (
    (role_code = 'OWNER' AND email = NULLIF(current_setting('bf.owner_email',true),''))
    OR (role_code = 'SUPER_ADMIN' AND tenant_id IS NULL AND
        NULLIF(current_setting('bf.admin_login',true),'') IN (email,username))
) WITH CHECK (false);
CREATE POLICY registration_conflict ON users FOR SELECT USING (
    email = NULLIF(current_setting('bf.register_email',true),'')
    OR phone = NULLIF(current_setting('bf.register_phone',true),'')
);
CREATE POLICY pending_signup ON users FOR INSERT WITH CHECK (
    tenant_id IS NULL AND status = 'PENDING_STORE' AND role_code IS NULL
    AND email = NULLIF(current_setting('bf.register_email',true),'')
    AND phone = NULLIF(current_setting('bf.register_phone',true),'')
);
CREATE POLICY platform_directory ON users FOR SELECT USING (
    current_setting('bf.owner_directory',true) = 'summary'
    AND EXISTS (
        SELECT 1 FROM tenants t WHERE t.owner_id = users.id
        AND (users.tenant_id = t.id OR users.role_code = 'OWNER'))
);

-- MFA and membership changes must still invalidate prior credentials.
CREATE OR REPLACE FUNCTION auth_touch_membership_state() RETURNS trigger LANGUAGE plpgsql SET search_path FROM CURRENT SET bf.auth_subject = '' AS $$
DECLARE actor UUID;
BEGIN
    -- Parent lock order is shared by all identity operations, including direct role writes.
    FOR actor IN SELECT DISTINCT x FROM unnest(ARRAY[
        CASE WHEN TG_OP <> 'INSERT' THEN OLD.user_id END,
        CASE WHEN TG_OP <> 'DELETE' THEN NEW.user_id END]) AS x WHERE x IS NOT NULL ORDER BY x
    LOOP
        PERFORM set_config('bf.auth_subject', actor::text, true);
        PERFORM id FROM users WHERE id = actor FOR UPDATE;
        IF FOUND THEN
            INSERT INTO auth_identity_state(user_id, revision) VALUES (actor, 1)
            ON CONFLICT (user_id) DO UPDATE SET revision = auth_identity_state.revision + 1;
        END IF;
    END LOOP;
    RETURN NULL;
END $$;
