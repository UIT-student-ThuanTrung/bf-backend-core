-- Legacy product_recipes remains intact until an explicit product -> variant mapping is supplied.
CREATE TABLE recipes (
    recipe_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    owner_type VARCHAR(30) NOT NULL CHECK (owner_type IN ('PRODUCT_VARIANT', 'OPTION_ITEM')),
    owner_id UUID NOT NULL,
    version INTEGER NOT NULL CHECK (version >= 1),
    effective_from TIMESTAMPTZ NOT NULL,
    status VARCHAR(10) NOT NULL CHECK (status IN ('DRAFT', 'ACTIVE', 'ARCHIVED')),
    CONSTRAINT uk_recipe_owner_version UNIQUE (tenant_id, owner_type, owner_id, version),
    CONSTRAINT uk_recipe_tenant_id UNIQUE (tenant_id, recipe_id)
);
CREATE INDEX idx_recipe_owner_effective ON recipes(tenant_id, owner_type, owner_id, effective_from DESC, version DESC);
CREATE TABLE recipe_lines (
    recipe_line_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    recipe_id UUID NOT NULL,
    ingredient_id UUID NOT NULL,
    quantity NUMERIC(12,3) NOT NULL CHECK (quantity > 0),
    unit VARCHAR(30) NOT NULL,
    waste_pct NUMERIC(5,2) NOT NULL CHECK (waste_pct BETWEEN 0 AND 100),
    stock_unit VARCHAR(30) NOT NULL,
    conversion_factor NUMERIC(12,4) NOT NULL CHECK (conversion_factor > 0),
    CONSTRAINT fk_recipe_line_tenant FOREIGN KEY (tenant_id, recipe_id) REFERENCES recipes(tenant_id, recipe_id),
    CONSTRAINT uk_recipe_line_ingredient UNIQUE (tenant_id, recipe_id, ingredient_id)
);
