-- New MFA state only. No legacy secret conversion or bootstrap authorization backfill.
CREATE TABLE auth_mfa_episodes (
    user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    episode_id UUID NOT NULL UNIQUE,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    failures INTEGER NOT NULL DEFAULT 0 CHECK (failures BETWEEN 0 AND 5),
    CHECK (expires_at > created_at)
);
CREATE TABLE auth_mfa_bootstrap_authorizations (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    security_revision BIGINT NOT NULL,
    approval_reference TEXT NOT NULL CHECK (length(trim(approval_reference)) > 0),
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ
);
CREATE INDEX mfa_bootstrap_actor ON auth_mfa_bootstrap_authorizations(user_id);
CREATE TABLE auth_mfa_challenges (
    proof_hash VARCHAR(64) PRIMARY KEY CHECK (proof_hash ~ '^[a-f0-9]{64}$'),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    purpose VARCHAR(32) NOT NULL CHECK (purpose IN ('MFA_VERIFY','MFA_INITIAL_ENROLL')),
    security_revision BIGINT NOT NULL,
    -- Episode identity is retained on retired challenges after the account starts a new episode.
    episode_id UUID NOT NULL,
    bootstrap_id UUID REFERENCES auth_mfa_bootstrap_authorizations(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    expires_at TIMESTAMPTZ NOT NULL,
    failures INTEGER NOT NULL DEFAULT 0 CHECK (failures BETWEEN 0 AND 5),
    consumed_at TIMESTAMPTZ,
    pending_factor TEXT,
    CHECK (expires_at > created_at),
    CHECK ((purpose = 'MFA_VERIFY' AND bootstrap_id IS NULL AND pending_factor IS NULL)
        OR (purpose = 'MFA_INITIAL_ENROLL' AND bootstrap_id IS NOT NULL))
);
CREATE UNIQUE INDEX mfa_one_active_challenge ON auth_mfa_challenges(user_id) WHERE consumed_at IS NULL;
CREATE TABLE auth_mfa_factors (
    user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    ciphertext TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);
CREATE TRIGGER identity_encrypted_factor_transition AFTER INSERT OR UPDATE OR DELETE ON auth_mfa_factors
FOR EACH ROW EXECUTE FUNCTION auth_touch_membership_state();
REVOKE ALL ON auth_mfa_bootstrap_authorizations FROM PUBLIC;
-- Deployment must grant its runtime role SELECT and UPDATE(consumed_at), never issuance rights.
-- Eligibility issuance belongs to a separately approved Security/Ops provisioning principal.
