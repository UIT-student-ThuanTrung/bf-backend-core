-- Phase 1 (US-58): Platform Admin & Tenant Management

-- 1. Update check constraint on users.role_code to include SUPER_ADMIN, MANAGER, WAITER
ALTER TABLE users DROP CONSTRAINT IF EXISTS chk_user_role_code;
ALTER TABLE users ADD CONSTRAINT chk_user_role_code 
    CHECK (role_code IS NULL OR role_code IN ('OWNER', 'MANAGER', 'CASHIER', 'WAITER', 'KITCHEN', 'STOREKEEPER', 'SUPER_ADMIN'));

-- 2. Seed SUPER_ADMIN role into roles table
INSERT INTO roles (role_code, role_name, description) VALUES
('SUPER_ADMIN', 'Quản trị viên nền tảng', 'Toàn quyền quản trị và vận hành toàn bộ hệ sinh thái SaaS')
ON CONFLICT (role_code) DO NOTHING;

-- 3. Extend tenants table with subscription & suspension details
ALTER TABLE tenants ADD COLUMN IF NOT EXISTS subscription_plan VARCHAR(50) DEFAULT 'FREE_TRIAL' NOT NULL;
ALTER TABLE tenants ADD COLUMN IF NOT EXISTS plan_expires_at TIMESTAMPTZ NULL;
ALTER TABLE tenants ADD COLUMN IF NOT EXISTS suspension_reason TEXT NULL;
ALTER TABLE tenants ADD COLUMN IF NOT EXISTS suspended_at TIMESTAMPTZ NULL;

CREATE INDEX IF NOT EXISTS idx_tenants_status ON tenants(status);
CREATE INDEX IF NOT EXISTS idx_tenants_subscription_plan ON tenants(subscription_plan);

-- 4. Extend users table for 2FA support
ALTER TABLE users ADD COLUMN IF NOT EXISTS two_factor_enabled BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE users ADD COLUMN IF NOT EXISTS two_factor_secret VARCHAR(64) NULL;

-- 5. Create platform_audit_logs table (append-only)
CREATE TABLE IF NOT EXISTS platform_audit_logs (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    admin_id UUID NOT NULL REFERENCES users(id),
    admin_username VARCHAR(100) NOT NULL,
    action VARCHAR(50) NOT NULL,
    target_tenant_id UUID REFERENCES tenants(id) ON DELETE SET NULL,
    details JSONB NULL,
    reason TEXT NOT NULL,
    ip_address VARCHAR(45) NULL,
    user_agent VARCHAR(255) NULL,
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_platform_audit_target_tenant ON platform_audit_logs(target_tenant_id);
CREATE INDEX IF NOT EXISTS idx_platform_audit_created_at ON platform_audit_logs(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_platform_audit_action ON platform_audit_logs(action);
CREATE INDEX IF NOT EXISTS idx_platform_audit_admin_id ON platform_audit_logs(admin_id);

-- 6. Create tenant_support_access_logs table
CREATE TABLE IF NOT EXISTS tenant_support_access_logs (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    tenant_id UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    admin_id UUID NOT NULL REFERENCES users(id),
    ticket_number VARCHAR(100) NOT NULL,
    reason TEXT NOT NULL,
    consent_basis VARCHAR(50) DEFAULT 'TERMS_OF_SERVICE' NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ NULL,
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_support_access_tenant ON tenant_support_access_logs(tenant_id, expires_at);
CREATE INDEX IF NOT EXISTS idx_support_access_admin ON tenant_support_access_logs(admin_id);

