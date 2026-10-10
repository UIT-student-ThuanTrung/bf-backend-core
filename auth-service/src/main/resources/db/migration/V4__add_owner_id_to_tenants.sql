-- Phase 1 (US-01): Allow 1 owner account to create and manage multiple stores
ALTER TABLE tenants ADD COLUMN IF NOT EXISTS owner_id UUID REFERENCES users(id) ON DELETE SET NULL;

CREATE INDEX IF NOT EXISTS idx_tenants_owner_id ON tenants(owner_id);
