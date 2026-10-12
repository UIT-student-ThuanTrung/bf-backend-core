-- Phase 1 (US-02 / Task #15): Staff PIN registration & unique username per tenant

-- 1. Ensure role_code is nullable during Step 1 (pending store) and constrained to valid roles
ALTER TABLE users ALTER COLUMN role_code DROP NOT NULL;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'chk_user_role_code'
    ) THEN
        ALTER TABLE users ADD CONSTRAINT chk_user_role_code 
        CHECK (role_code IS NULL OR role_code IN ('OWNER', 'CASHIER', 'KITCHEN', 'STOREKEEPER'));
    END IF;
END $$;

-- 2. Drop legacy case-sensitive unique constraint if present
ALTER TABLE users DROP CONSTRAINT IF EXISTS uk_user_tenant_username;

-- 3. Create case-insensitive unique index on (tenant_id, LOWER(username)) for multi-tenant staff & owners
CREATE UNIQUE INDEX IF NOT EXISTS uk_users_tenant_username_lower 
ON users (tenant_id, LOWER(username)) 
WHERE tenant_id IS NOT NULL;
