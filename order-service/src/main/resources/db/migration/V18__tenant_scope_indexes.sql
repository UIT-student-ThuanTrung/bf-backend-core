CREATE INDEX order_outbox_tenant_scope_idx
    ON order_outbox (tenant_id, branch_id, created_at);
