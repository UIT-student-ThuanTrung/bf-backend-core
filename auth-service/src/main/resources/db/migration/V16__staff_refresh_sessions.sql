-- Auth credential metadata, like auth_access_user_state; never exposed by a tenant data API.
CREATE TABLE staff_refresh_sessions (
    id UUID PRIMARY KEY,
    token_hash VARCHAR(64) NOT NULL UNIQUE,
    user_id UUID NOT NULL REFERENCES users(id),
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    branch_id UUID NOT NULL REFERENCES branches(id),
    assigned_branch_id UUID REFERENCES branches(id),
    role_code VARCHAR(30) NOT NULL,
    user_revision BIGINT NOT NULL,
    tenant_revision BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    CHECK (expires_at > created_at AND expires_at <= created_at + INTERVAL '8 hours')
);
CREATE TABLE staff_refresh_access_tokens (
    token_key VARCHAR(64) PRIMARY KEY,
    session_id UUID NOT NULL REFERENCES staff_refresh_sessions(id)
);
