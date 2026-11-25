-- Additive identity lifecycle state. No historical account repair or eligibility backfill.
CREATE TABLE auth_identity_state (
    user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    revision BIGINT NOT NULL DEFAULT 0 CHECK (revision >= 0)
);

CREATE TABLE auth_identity_challenges (
    proof_hash VARCHAR(64) PRIMARY KEY CHECK (proof_hash ~ '^[a-f0-9]{64}$'),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    purpose VARCHAR(32) NOT NULL,
    security_revision BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    operation_mac VARCHAR(64),
    safe_receipt TEXT,
    CONSTRAINT identity_challenge_purpose CHECK (purpose IN ('FIRST_STORE')),
    CONSTRAINT identity_challenge_deadline CHECK (expires_at > created_at),
    CONSTRAINT identity_receipt_state CHECK (
        (consumed_at IS NULL AND operation_mac IS NULL AND safe_receipt IS NULL)
        OR (consumed_at IS NOT NULL AND operation_mac IS NOT NULL AND safe_receipt IS NOT NULL))
);
CREATE INDEX identity_challenge_account ON auth_identity_challenges(user_id, purpose);

CREATE FUNCTION auth_touch_identity_state() RETURNS trigger LANGUAGE plpgsql SET search_path FROM CURRENT AS $$
BEGIN
    IF ROW(OLD.password_hash, OLD.role_code, OLD.status, OLD.tenant_id, OLD.username, OLD.email, OLD.phone,
           OLD.two_factor_enabled, OLD.two_factor_secret)
       IS DISTINCT FROM
       ROW(NEW.password_hash, NEW.role_code, NEW.status, NEW.tenant_id, NEW.username, NEW.email, NEW.phone,
           NEW.two_factor_enabled, NEW.two_factor_secret) THEN
        INSERT INTO auth_identity_state(user_id, revision) VALUES (NEW.id, 1)
        ON CONFLICT (user_id) DO UPDATE SET revision = auth_identity_state.revision + 1;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER identity_user_transition AFTER UPDATE ON users
FOR EACH ROW EXECUTE FUNCTION auth_touch_identity_state();

CREATE FUNCTION auth_touch_membership_state() RETURNS trigger LANGUAGE plpgsql SET search_path FROM CURRENT AS $$
DECLARE actor UUID;
BEGIN
    -- Parent lock order is shared by all identity operations, including direct role writes.
    FOR actor IN SELECT DISTINCT x FROM unnest(ARRAY[
        CASE WHEN TG_OP <> 'INSERT' THEN OLD.user_id END,
        CASE WHEN TG_OP <> 'DELETE' THEN NEW.user_id END]) AS x WHERE x IS NOT NULL ORDER BY x
    LOOP
        PERFORM id FROM users WHERE id = actor FOR UPDATE;
        IF FOUND THEN
            INSERT INTO auth_identity_state(user_id, revision) VALUES (actor, 1)
            ON CONFLICT (user_id) DO UPDATE SET revision = auth_identity_state.revision + 1;
        END IF;
    END LOOP;
    RETURN NULL;
END $$;
CREATE TRIGGER identity_membership_transition AFTER INSERT OR UPDATE OR DELETE ON user_roles
FOR EACH ROW EXECUTE FUNCTION auth_touch_membership_state();
