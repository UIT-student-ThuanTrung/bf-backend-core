CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

CREATE TABLE tenants (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    tenant_code VARCHAR(50) NOT NULL,
    tenant_name VARCHAR(255) NOT NULL,
    status VARCHAR(30) DEFAULT 'ACTIVE',
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_tenant_code UNIQUE (tenant_code)
);

CREATE TABLE users (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    tenant_id UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    username VARCHAR(100) NOT NULL,
    email VARCHAR(100) NULL,
    phone VARCHAR(20) NULL,
    password_hash VARCHAR(255) NOT NULL,
    full_name VARCHAR(100) NOT NULL,
    role_code VARCHAR(30) NOT NULL,
    status VARCHAR(30) DEFAULT 'ACTIVE',
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_user_tenant_username UNIQUE (tenant_id, username)
);

CREATE TABLE roles (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    role_code VARCHAR(30) NOT NULL,
    role_name VARCHAR(100) NOT NULL,
    description VARCHAR(255) NULL,
    CONSTRAINT uk_role_code UNIQUE (role_code)
);

CREATE TABLE user_roles (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    role_id UUID NOT NULL REFERENCES roles(id) ON DELETE CASCADE,
    CONSTRAINT uk_user_role UNIQUE (user_id, role_id)
);

-- Seed default roles for F&B multi-tenant system
INSERT INTO roles (role_code, role_name, description) VALUES
('OWNER', 'Chủ cửa hàng', 'Toàn quyền quản trị gian hàng và cấu hình hệ thống'),
('CASHIER', 'Thu ngân', 'Thao tác bán hàng, chọn bàn, tạo đơn, chốt ca'),
('KITCHEN', 'Bếp / Bar', 'Tiếp nhận đơn chế biến và cập nhật trạng thái món'),
('STOREKEEPER', 'Thủ kho', 'Quản lý nguyên liệu, nhập kho và kiểm kê')
ON CONFLICT (role_code) DO NOTHING;
