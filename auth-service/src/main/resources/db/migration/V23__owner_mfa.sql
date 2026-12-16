CREATE TABLE auth_owner_mfa_pending (
    user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    proof_hash CHAR(64) UNIQUE NOT NULL,
    purpose VARCHAR(24) NOT NULL CHECK (purpose IN ('VERIFY','REENROLL','FIRST_CONFIRM','RECOVERY_CONFIRM')),
    revision BIGINT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    tenant_id UUID REFERENCES tenants(id),
    pending_factor TEXT
);

CREATE TABLE auth_owner_mfa_reenrollment (
    user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE
);

CREATE TABLE auth_owner_mfa_backup_codes (
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    proof_hash CHAR(64) NOT NULL,
    PRIMARY KEY (user_id, proof_hash)
);

CREATE TABLE auth_owner_mfa_audit (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id UUID NOT NULL,
    action VARCHAR(24) NOT NULL CHECK (action IN ('ENROLLED','RECOVERED','REENROLLED')),
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);
