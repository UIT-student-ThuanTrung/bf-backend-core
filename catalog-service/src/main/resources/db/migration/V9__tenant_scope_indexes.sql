CREATE INDEX option_items_tenant_scope_idx
    ON option_items (tenant_id, option_group_id);

CREATE INDEX product_option_groups_tenant_scope_idx
    ON product_option_groups (tenant_id, product_id);
