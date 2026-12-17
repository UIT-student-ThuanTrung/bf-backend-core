CREATE INDEX cashbook_attachments_tenant_scope_idx
    ON cashbook_attachments (tenant_id, branch_id, entry_id);
