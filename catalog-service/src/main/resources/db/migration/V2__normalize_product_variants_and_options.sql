-- Phase 1 (v5 DB Migration): Normalize Product Variants (Sizes) and Option Groups/Items

-- 1. Bảng product_variants: Size và giá cơ sở của món
CREATE TABLE IF NOT EXISTS product_variants (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    product_id UUID NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    size_code VARCHAR(20) NOT NULL,
    size_name VARCHAR(40) NOT NULL,
    base_price NUMERIC(14, 0) NOT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_variant_product_size UNIQUE (product_id, size_code),
    CONSTRAINT chk_variant_base_price CHECK (base_price >= 0)
);

CREATE INDEX IF NOT EXISTS idx_product_variants_tenant_product ON product_variants (tenant_id, product_id);

-- 2. Bảng option_groups: Nhóm tùy chọn (Đường, Đá, Topping)
CREATE TABLE IF NOT EXISTS option_groups (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    group_code VARCHAR(30) NOT NULL,
    group_name VARCHAR(80) NOT NULL,
    selection_type VARCHAR(10) NOT NULL, -- SINGLE, MULTI
    min_select INT NOT NULL DEFAULT 0,
    max_select INT NOT NULL DEFAULT 1,
    is_required BOOLEAN NOT NULL DEFAULT FALSE,
    sort_order INT NOT NULL DEFAULT 0,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_option_group_tenant_code UNIQUE (tenant_id, group_code),
    CONSTRAINT chk_option_group_select CHECK (max_select >= min_select)
);

CREATE INDEX IF NOT EXISTS idx_option_groups_tenant ON option_groups (tenant_id);

-- 3. Bảng product_option_groups: Gán nhóm tùy chọn vào món
CREATE TABLE IF NOT EXISTS product_option_groups (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    product_id UUID NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    option_group_id UUID NOT NULL REFERENCES option_groups(id) ON DELETE CASCADE,
    sort_order INT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_product_option_group UNIQUE (product_id, option_group_id)
);

CREATE INDEX IF NOT EXISTS idx_pog_product ON product_option_groups (product_id);

-- 4. Bảng option_items: Lựa chọn chi tiết và Topping
CREATE TABLE IF NOT EXISTS option_items (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    option_group_id UUID NOT NULL REFERENCES option_groups(id) ON DELETE CASCADE,
    item_code VARCHAR(30) NOT NULL,
    item_name VARCHAR(80) NOT NULL,
    price_delta NUMERIC(14, 0) NOT NULL DEFAULT 0,
    is_topping BOOLEAN NOT NULL DEFAULT FALSE,
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    sort_order INT NOT NULL DEFAULT 0,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_option_item_group_code UNIQUE (option_group_id, item_code)
);

CREATE INDEX IF NOT EXISTS idx_option_items_group ON option_items (option_group_id);

-- 5. Tự động sinh variant mặc định (DEFAULT) cho các món hiện có
INSERT INTO product_variants (tenant_id, product_id, size_code, size_name, base_price, sort_order, is_active)
SELECT tenant_id, id, 'DEFAULT', 'Tiêu chuẩn', CAST(price AS NUMERIC(14, 0)), 0, TRUE
FROM products
WHERE id NOT IN (SELECT product_id FROM product_variants WHERE size_code = 'DEFAULT');
