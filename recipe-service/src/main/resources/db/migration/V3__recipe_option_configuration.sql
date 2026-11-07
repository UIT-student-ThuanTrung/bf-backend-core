-- A validated, immutable snapshot of Catalog selection constraints and per-recipe option rules.
-- Existing recipes intentionally receive no guessed policies.
CREATE TABLE recipe_option_configurations (
    recipe_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    configuration TEXT NOT NULL,
    CONSTRAINT fk_recipe_options_tenant FOREIGN KEY (tenant_id, recipe_id)
        REFERENCES recipes(tenant_id, recipe_id)
);
