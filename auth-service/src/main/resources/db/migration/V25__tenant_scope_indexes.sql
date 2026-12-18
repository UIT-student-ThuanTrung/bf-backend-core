CREATE INDEX auth_access_revocation_events_tenant_scope_idx
    ON auth_access_revocation_events (tenant_id, created_at);

CREATE INDEX auth_pos_bindings_tenant_scope_idx
    ON auth_pos_bindings (tenant_id, branch_id, device_id);

CREATE INDEX auth_pos_device_audit_tenant_scope_idx
    ON auth_pos_device_audit (tenant_id, branch_id, created_at);

CREATE INDEX receipt_approvals_tenant_scope_idx
    ON receipt_approvals (tenant_id, branch_id, target_id);

CREATE INDEX staff_refresh_sessions_tenant_scope_idx
    ON staff_refresh_sessions (tenant_id, user_id);
