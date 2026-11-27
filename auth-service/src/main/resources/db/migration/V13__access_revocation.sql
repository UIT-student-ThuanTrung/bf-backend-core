-- Access JWT admission state only; no challenge lifecycle or bootstrap changes.
-- General access metadata is separate: never backfill D02 identity/enrollment state.
CREATE TABLE auth_access_user_state (
 user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
 revision BIGINT NOT NULL DEFAULT 0 CHECK (revision >= 0)
);
INSERT INTO auth_access_user_state(user_id) SELECT id FROM users;
-- V11/V12 already inventory password, role, status, identifiers, tenant, MFA factor
-- and membership mutations. Mirror only actual security revisions, never initial
-- challenge-only revision-zero creation. Missing access metadata stays fail-closed.
CREATE FUNCTION auth_propagate_identity_access_revision() RETURNS trigger LANGUAGE plpgsql SET search_path FROM CURRENT AS $$
BEGIN
 IF TG_OP='INSERT' THEN
  IF NEW.revision=0 THEN RETURN NEW; END IF;
 ELSE
  IF OLD.revision IS NOT DISTINCT FROM NEW.revision THEN RETURN NEW; END IF;
 END IF;
 UPDATE auth_access_user_state SET revision=revision+1 WHERE user_id=NEW.user_id;
 RETURN NEW;
END $$;
CREATE TRIGGER access_identity_revision AFTER INSERT OR UPDATE ON auth_identity_state
 FOR EACH ROW EXECUTE FUNCTION auth_propagate_identity_access_revision();
CREATE TABLE auth_access_tenant_state (
 tenant_id UUID PRIMARY KEY REFERENCES tenants(id) ON DELETE CASCADE,
 revision BIGINT NOT NULL DEFAULT 0 CHECK (revision >= 0)
);
INSERT INTO auth_access_tenant_state(tenant_id) SELECT id FROM tenants;
CREATE FUNCTION auth_touch_tenant_access_state() RETURNS trigger LANGUAGE plpgsql SET search_path FROM CURRENT AS $$
BEGIN
 IF TG_OP = 'INSERT' THEN
  INSERT INTO auth_access_tenant_state(tenant_id) VALUES (NEW.id) ON CONFLICT DO NOTHING;
 ELSIF OLD.status IS DISTINCT FROM NEW.status THEN
  INSERT INTO auth_access_tenant_state(tenant_id,revision) VALUES (NEW.id,1)
  ON CONFLICT (tenant_id) DO UPDATE SET revision=auth_access_tenant_state.revision+1;
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER access_tenant_transition AFTER INSERT OR UPDATE ON tenants
 FOR EACH ROW EXECUTE FUNCTION auth_touch_tenant_access_state();
CREATE TABLE auth_access_token_revocations (
 token_key VARCHAR(64) PRIMARY KEY CHECK(token_key ~ '^[a-f0-9]{64}$'),
 user_id UUID NOT NULL REFERENCES users(id),
 expires_at TIMESTAMPTZ NOT NULL,
 revoked_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX access_tombstone_expiry ON auth_access_token_revocations(expires_at);
CREATE TABLE auth_access_revocation_events (
 event_key VARCHAR(128) PRIMARY KEY,
 user_id UUID REFERENCES users(id),
 tenant_id UUID REFERENCES tenants(id),
 action VARCHAR(32) NOT NULL,
 created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);
-- Audit is append-only to the application; runtime privileges require operational provisioning.
REVOKE ALL ON auth_access_revocation_events FROM PUBLIC;

-- Initialize only security metadata for new users; never enrollment eligibility.
CREATE FUNCTION auth_initialize_access_user() RETURNS trigger LANGUAGE plpgsql SET search_path FROM CURRENT AS $$
BEGIN
 INSERT INTO auth_access_user_state(user_id) VALUES (NEW.id) ON CONFLICT DO NOTHING;
 RETURN NEW;
END $$;
CREATE TRIGGER access_user_initialize AFTER INSERT ON users FOR EACH ROW EXECUTE FUNCTION auth_initialize_access_user();
