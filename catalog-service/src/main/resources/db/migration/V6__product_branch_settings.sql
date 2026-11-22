-- V4: Bảng cấu hình trạng thái món theo từng chi nhánh (US-12, Mục 5.4.8 DB v5)
CREATE TABLE IF NOT EXISTS product_branch_settings (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    product_id UUID NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    is_available BOOLEAN NOT NULL DEFAULT TRUE,
    unavailable_reason VARCHAR(60),
    reason_detail VARCHAR(255),
    available_again_at TIMESTAMPTZ,
    updated_by UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_product_branch UNIQUE (tenant_id, branch_id, product_id)
);

CREATE INDEX IF NOT EXISTS idx_product_branch_lookup 
    ON product_branch_settings (tenant_id, branch_id, product_id);

CREATE INDEX IF NOT EXISTS idx_product_branch_unavailable 
    ON product_branch_settings (tenant_id, branch_id, is_available) 
    WHERE is_available = FALSE;

-- Bảng nhật ký thay đổi trạng thái món ăn (Audit Log)
CREATE TABLE IF NOT EXISTS product_availability_logs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    product_id UUID NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    action VARCHAR(30) NOT NULL,
    reason VARCHAR(60),
    reason_detail VARCHAR(255),
    actor_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_prod_avail_logs_search 
    ON product_availability_logs (tenant_id, branch_id, product_id, created_at DESC);
