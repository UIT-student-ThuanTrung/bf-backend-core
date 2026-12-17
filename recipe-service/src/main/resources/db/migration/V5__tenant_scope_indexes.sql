CREATE INDEX recipe_option_configurations_tenant_scope_idx
    ON recipe_option_configurations (tenant_id, recipe_id);
