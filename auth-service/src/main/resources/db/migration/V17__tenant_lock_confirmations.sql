-- Global platform operation metadata. A proof is bound to its actor and exact target transition.
CREATE TABLE auth_tenant_lock_confirmations (
    proof_hash VARCHAR(64) PRIMARY KEY,
    admin_id UUID NOT NULL REFERENCES users(id),
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    target_status VARCHAR(30) NOT NULL CHECK (target_status IN ('SUSPENDED', 'INACTIVE')),
    reason_hash VARCHAR(64) NOT NULL,
    admin_revision BIGINT NOT NULL,
    tenant_revision BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    used_at TIMESTAMPTZ,
    CHECK (expires_at = created_at + INTERVAL '5 minutes')
);
CREATE INDEX tenant_lock_confirmation_scope ON auth_tenant_lock_confirmations(tenant_id, admin_id);
