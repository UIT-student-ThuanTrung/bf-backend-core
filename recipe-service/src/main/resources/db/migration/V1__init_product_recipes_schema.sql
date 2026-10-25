CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

CREATE TABLE product_recipes (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    tenant_id UUID NOT NULL,
    selling_product_id UUID NOT NULL,
    raw_material_id UUID NOT NULL,
    quantity DECIMAL(12, 3) NOT NULL,
    unit VARCHAR(30) NOT NULL,
    conversion_factor DECIMAL(12, 4) NOT NULL DEFAULT 1.0000,
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_recipe_tenant_product_material UNIQUE (tenant_id, selling_product_id, raw_material_id)
);

CREATE INDEX idx_recipe_tenant_product ON product_recipes (tenant_id, selling_product_id);

