ALTER TABLE auth_pos_device_audit ENABLE ROW LEVEL SECURITY;
ALTER TABLE auth_pos_device_audit FORCE ROW LEVEL SECURITY;
CREATE POLICY audit_device_scope ON auth_pos_device_audit USING (
    tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid
    AND branch_id = NULLIF(current_setting('app.branch_id', true), '')::uuid
);

ALTER TABLE auth_pos_bindings ENABLE ROW LEVEL SECURITY;
ALTER TABLE auth_pos_bindings FORCE ROW LEVEL SECURITY;
CREATE POLICY pos_binding_scope ON auth_pos_bindings USING (
    tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid
    AND branch_id = NULLIF(current_setting('app.branch_id', true), '')::uuid
);
-- Authentication must see the binding for the presented credential even when
-- its claimed tenant is wrong. The verifier then rejects that discrepancy.
CREATE POLICY pos_credential_check ON auth_pos_bindings FOR SELECT USING (
    token_key = NULLIF(current_setting('bf.pos_key', true), '')
    OR session_id IN (SELECT session_id FROM staff_refresh_access_tokens
                      WHERE token_key = NULLIF(current_setting('bf.pos_key', true), ''))
);

ALTER TABLE staff_refresh_sessions ENABLE ROW LEVEL SECURITY;
ALTER TABLE staff_refresh_sessions FORCE ROW LEVEL SECURITY;
CREATE POLICY staff_session_scope ON staff_refresh_sessions USING (
    tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid
    AND branch_id = NULLIF(current_setting('app.branch_id', true), '')::uuid
);
-- A refresh begins with a proof digest, before the session scope is known.
CREATE POLICY refresh_proof ON staff_refresh_sessions FOR SELECT USING (
    token_hash = NULLIF(current_setting('bf.refresh_hash', true), '')
);
CREATE POLICY refresh_lock ON staff_refresh_sessions FOR UPDATE USING (
    token_hash = NULLIF(current_setting('bf.refresh_hash', true), '')
) WITH CHECK (false);
CREATE POLICY logout_session ON staff_refresh_sessions FOR SELECT USING (
    id IN (SELECT session_id FROM staff_refresh_access_tokens
           WHERE token_key = NULLIF(current_setting('bf.logout_key', true), ''))
);
CREATE POLICY logout_revoke ON staff_refresh_sessions FOR UPDATE USING (
    id IN (SELECT session_id FROM staff_refresh_access_tokens
           WHERE token_key = NULLIF(current_setting('bf.logout_key', true), ''))
) WITH CHECK (
    revoked_at IS NOT NULL AND id IN (SELECT session_id FROM staff_refresh_access_tokens
           WHERE token_key = NULLIF(current_setting('bf.logout_key', true), ''))
);

-- Pending enrollment may precede selection of a store. Owner identity
-- controls replacement, an exact proof digest controls redemption.
ALTER TABLE auth_owner_mfa_pending ENABLE ROW LEVEL SECURITY;
ALTER TABLE auth_owner_mfa_pending FORCE ROW LEVEL SECURITY;
CREATE POLICY owner_mfa_issue ON auth_owner_mfa_pending USING (
    user_id = NULLIF(current_setting('bf.mfa_actor',true),'')::uuid
);
CREATE POLICY owner_mfa_read ON auth_owner_mfa_pending FOR SELECT USING (
    proof_hash = NULLIF(current_setting('bf.mfa_digest',true),'')
);
CREATE POLICY owner_mfa_consume ON auth_owner_mfa_pending FOR DELETE USING (
    proof_hash = NULLIF(current_setting('bf.mfa_digest',true),'')
);

ALTER TABLE auth_tenant_lock_confirmations ENABLE ROW LEVEL SECURITY;
ALTER TABLE auth_tenant_lock_confirmations FORCE ROW LEVEL SECURITY;
CREATE POLICY confirmation_scope ON auth_tenant_lock_confirmations USING (
    tenant_id = NULLIF(current_setting('bf.lock_target',true),'')::uuid
    AND admin_id = NULLIF(current_setting('bf.lock_actor',true),'')::uuid
);

-- Revocations contain either a user or a tenant, never both.
ALTER TABLE auth_access_revocation_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE auth_access_revocation_events FORCE ROW LEVEL SECURITY;
CREATE POLICY record_revocation ON auth_access_revocation_events FOR INSERT WITH CHECK (
    (tenant_id IS NULL AND user_id = NULLIF(current_setting('bf.revoke_user',true),'')::uuid)
    OR (user_id IS NULL AND tenant_id = NULLIF(current_setting('bf.revoke_target',true),'')::uuid)
);

ALTER TABLE branch_payment_settings ENABLE ROW LEVEL SECURITY;
ALTER TABLE branch_payment_settings FORCE ROW LEVEL SECURITY;
CREATE POLICY payment_scope ON branch_payment_settings USING (
    tenant_id = NULLIF(current_setting('bf.payment_tenant',true),'')::uuid
    AND branch_id = NULLIF(current_setting('bf.payment_branch',true),'')::uuid
);

ALTER TABLE branch_payment_settings_audit ENABLE ROW LEVEL SECURITY;
ALTER TABLE branch_payment_settings_audit FORCE ROW LEVEL SECURITY;
CREATE POLICY payment_scope ON branch_payment_settings_audit USING (
    tenant_id = NULLIF(current_setting('bf.payment_tenant',true),'')::uuid
    AND branch_id = NULLIF(current_setting('bf.payment_branch',true),'')::uuid
);
