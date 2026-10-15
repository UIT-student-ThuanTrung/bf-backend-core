CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

-- 1. Bảng categories: Danh mục Món ăn / Đồ uống
CREATE TABLE IF NOT EXISTS categories (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    category_code VARCHAR(30) NOT NULL,
    category_name VARCHAR(100) NOT NULL,
    description VARCHAR(255),
    display_order INT NOT NULL DEFAULT 0,
    status VARCHAR(30) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_category_tenant_code UNIQUE (tenant_id, category_code)
);

-- Chỉ mục B-Tree hỗ trợ lọc và sắp xếp danh mục theo gian hàng
CREATE INDEX idx_categories_tenant ON categories (tenant_id);
CREATE INDEX idx_categories_tenant_display ON categories (tenant_id, display_order);

-- 2. Bảng products: Món ăn, Đồ uống & Topping bán kèm
CREATE TABLE IF NOT EXISTS products (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    category_id UUID NOT NULL,
    product_code VARCHAR(50) NOT NULL,
    product_name VARCHAR(150) NOT NULL,
    price DECIMAL(12, 2) NOT NULL,
    unit VARCHAR(30) NOT NULL,
    image_url VARCHAR(255),
    options_config JSONB NULL,
    is_topping BOOLEAN NOT NULL DEFAULT FALSE,
    status VARCHAR(30) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_product_tenant_code UNIQUE (tenant_id, product_code),
    CONSTRAINT fk_product_category FOREIGN KEY (category_id) REFERENCES categories (id) ON DELETE RESTRICT
);

-- B-Tree Indexes tối ưu hóa nạp thực đơn POS theo nhóm món và trạng thái (<150ms)
CREATE INDEX idx_products_tenant_category ON products (tenant_id, category_id);
CREATE INDEX idx_products_tenant_status ON products (tenant_id, status);
CREATE INDEX idx_products_tenant_topping ON products (tenant_id, is_topping);

-- GIN Index trên trường JSONB options_config phục vụ truy vấn containment & json path
CREATE INDEX idx_products_options_config_gin ON products USING gin (options_config);
