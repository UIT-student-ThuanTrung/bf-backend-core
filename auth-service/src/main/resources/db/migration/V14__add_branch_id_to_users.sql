-- Phase 2: Add branch_id to users table for staff-branch assignment
ALTER TABLE users ADD COLUMN IF NOT EXISTS branch_id UUID REFERENCES branches(id) ON DELETE SET NULL;

CREATE INDEX IF NOT EXISTS idx_users_tenant_branch ON users (tenant_id, branch_id);
