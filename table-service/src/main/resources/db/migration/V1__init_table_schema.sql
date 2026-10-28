-- Migration V1: Initialize Table and Area Schema for table-service
-- Follows DB Architecture v5 standards (Multi-tenancy RLS, UUID, Numeric(14,0) VND)

CREATE TABLE IF NOT EXISTS areas (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    area_code VARCHAR(30) NOT NULL,
    area_name VARCHAR(100) NOT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uk_area_tenant_branch_code UNIQUE (tenant_id, branch_id, area_code)
);

CREATE INDEX IF NOT EXISTS idx_areas_tenant_branch ON areas(tenant_id, branch_id) WHERE is_active = TRUE;

CREATE TABLE IF NOT EXISTS tables (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    area_id UUID NOT NULL REFERENCES areas(id) ON DELETE RESTRICT,
    table_code VARCHAR(30) NOT NULL,
    table_name VARCHAR(100) NOT NULL,
    capacity INT NOT NULL DEFAULT 4 CHECK (capacity >= 1),
    pos_x INT NOT NULL DEFAULT 0,
    pos_y INT NOT NULL DEFAULT 0,
    status VARCHAR(20) NOT NULL DEFAULT 'AVAILABLE'
        CHECK (status IN ('AVAILABLE', 'OCCUPIED', 'BILLING', 'RESERVED')),
    current_order_id UUID,
    current_order_code VARCHAR(50),
    current_amount NUMERIC(14, 0) NOT NULL DEFAULT 0,
    occupied_at TIMESTAMPTZ,
    version INT NOT NULL DEFAULT 0,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uk_table_tenant_branch_code UNIQUE (tenant_id, branch_id, table_code)
);

CREATE INDEX IF NOT EXISTS idx_tables_tenant_branch_area ON tables(tenant_id, branch_id, area_id) WHERE is_active = TRUE;
CREATE INDEX IF NOT EXISTS idx_tables_status ON tables(tenant_id, branch_id, status);

-- Row Level Security (RLS) policies for multi-tenant isolation
ALTER TABLE areas ENABLE ROW LEVEL SECURITY;
ALTER TABLE areas FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS tenant_isolation_areas ON areas;
CREATE POLICY tenant_isolation_areas ON areas
    USING (tenant_id = current_setting('app.tenant_id', true)::uuid);

ALTER TABLE tables ENABLE ROW LEVEL SECURITY;
ALTER TABLE tables FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS tenant_isolation_tables ON tables;
CREATE POLICY tenant_isolation_tables ON tables
    USING (tenant_id = current_setting('app.tenant_id', true)::uuid);
