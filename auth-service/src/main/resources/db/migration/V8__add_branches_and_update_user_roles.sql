-- Phase 1 (v5 DB Migration): Add branches table and update user_roles with tenant_id

-- 1. Create branches table
CREATE TABLE IF NOT EXISTS branches (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    tenant_id UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    branch_code VARCHAR(30) NOT NULL,
    name VARCHAR(120) NOT NULL,
    address VARCHAR(255),
    phone VARCHAR(15),
    timezone VARCHAR(40) NOT NULL DEFAULT 'Asia/Ho_Chi_Minh',
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_branch_tenant_code UNIQUE (tenant_id, branch_code)
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_branch_default ON branches (tenant_id) WHERE is_default;
CREATE INDEX IF NOT EXISTS idx_branches_tenant ON branches (tenant_id);

-- 2. Seed default branch for any existing tenants
INSERT INTO branches (tenant_id, branch_code, name, is_default, status)
SELECT id, 'CN-DEFAULT', tenant_name || ' - Chi nhánh chính', TRUE, 'ACTIVE'
FROM tenants
WHERE id NOT IN (SELECT tenant_id FROM branches WHERE is_default = TRUE);

-- 3. Add tenant_id to user_roles
ALTER TABLE user_roles ADD COLUMN IF NOT EXISTS tenant_id UUID;

-- Backfill tenant_id from users
UPDATE user_roles ur
SET tenant_id = u.tenant_id
FROM users u
WHERE ur.user_id = u.id AND ur.tenant_id IS NULL;

-- Index for RLS and fast tenant-scoped authorization lookups
CREATE INDEX IF NOT EXISTS idx_user_roles_tenant_user ON user_roles (tenant_id, user_id);
