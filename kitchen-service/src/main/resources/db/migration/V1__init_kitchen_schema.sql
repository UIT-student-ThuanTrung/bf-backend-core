-- V1: Initialize schema for kitchen-service (US-39: Prep Areas & Dish Assignment)

CREATE TABLE IF NOT EXISTS prep_areas (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    area_code VARCHAR(30) NOT NULL,
    area_name VARCHAR(100) NOT NULL,
    printer_name VARCHAR(60),
    printer_ip VARCHAR(45),
    printer_port INTEGER DEFAULT 9100,
    kds_device_id UUID,
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    sort_order INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_prep_area_tenant_branch_code UNIQUE (tenant_id, branch_id, area_code)
);

CREATE TABLE IF NOT EXISTS prep_area_product_mappings (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    prep_area_id UUID NOT NULL REFERENCES prep_areas(id) ON DELETE CASCADE,
    target_type VARCHAR(20) NOT NULL, -- 'CATEGORY' or 'PRODUCT'
    target_id UUID NOT NULL,
    priority INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_prep_mapping_tenant_branch_target UNIQUE (tenant_id, branch_id, target_type, target_id)
);

CREATE TABLE IF NOT EXISTS staff_prep_area_assignments (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    user_id UUID NOT NULL,
    prep_area_id UUID NOT NULL REFERENCES prep_areas(id) ON DELETE CASCADE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_staff_prep_assignment UNIQUE (tenant_id, branch_id, user_id, prep_area_id)
);

CREATE INDEX IF NOT EXISTS idx_prep_areas_tenant_branch ON prep_areas(tenant_id, branch_id);
CREATE INDEX IF NOT EXISTS idx_prep_areas_default ON prep_areas(tenant_id, branch_id, is_default) WHERE is_default = TRUE;
CREATE INDEX IF NOT EXISTS idx_prep_mappings_search ON prep_area_product_mappings(tenant_id, branch_id, target_type, target_id);
CREATE INDEX IF NOT EXISTS idx_staff_prep_assignments_user ON staff_prep_area_assignments(tenant_id, branch_id, user_id);
