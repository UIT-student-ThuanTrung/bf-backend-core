-- US18 I1 Catalog only. No production evidence/configuration/policy seed.
CREATE TABLE catalog_evidence_requests (
 tenant_id uuid NOT NULL, branch_id uuid NOT NULL, request_id uuid NOT NULL,
 request_hash text NOT NULL CHECK(request_hash ~ '^[0-9a-f]{64}$'),
 canonical_request text NOT NULL CHECK(octet_length(canonical_request)<=1048576),
 state text NOT NULL DEFAULT 'RECEIVED' CHECK(state IN ('RECEIVED','CAPTURED','REJECTED')),
 evidence_id uuid, error_code text, error_status integer,
 received_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(tenant_id,branch_id,request_id),
 CHECK ((state='RECEIVED' AND evidence_id IS NULL AND error_code IS NULL AND error_status IS NULL)
 OR (state='CAPTURED' AND evidence_id IS NOT NULL AND error_code IS NULL AND error_status IS NULL)
 OR (state='REJECTED' AND evidence_id IS NULL AND error_code IS NOT NULL AND error_status BETWEEN 400 AND 499))
);
CREATE TABLE catalog_owner_evidence (
 tenant_id uuid NOT NULL, branch_id uuid NOT NULL, evidence_id uuid NOT NULL,
 request_id uuid NOT NULL, binding_request_id uuid NOT NULL, order_id uuid NOT NULL, send_part_id uuid NOT NULL,
 digest text NOT NULL CHECK(digest ~ '^[0-9a-f]{64}$'),
 canonical_json text NOT NULL CHECK(octet_length(canonical_json)<=1048576),
 captured_at timestamptz NOT NULL, expires_at timestamptz NOT NULL CHECK(expires_at>captured_at),
 PRIMARY KEY(tenant_id,branch_id,evidence_id), UNIQUE(tenant_id,branch_id,request_id),
 FOREIGN KEY(tenant_id,branch_id,request_id) REFERENCES catalog_evidence_requests(tenant_id,branch_id,request_id)
);
ALTER TABLE catalog_evidence_requests ADD CONSTRAINT fk_capture_outcome
 FOREIGN KEY(tenant_id,branch_id,evidence_id) REFERENCES catalog_owner_evidence(tenant_id,branch_id,evidence_id);
CREATE TABLE catalog_evidence_claims (
 tenant_id uuid NOT NULL, branch_id uuid NOT NULL, claim_request_id uuid NOT NULL, claim_id uuid NOT NULL,
 evidence_id uuid NOT NULL, request_hash text NOT NULL CHECK(request_hash ~ '^[0-9a-f]{64}$'),
 canonical_request text NOT NULL CHECK(octet_length(canonical_request)<=1048576),
 binding_request_id uuid NOT NULL, order_id uuid NOT NULL, send_part_id uuid NOT NULL,
 binding_content_digest text NOT NULL CHECK(binding_content_digest ~ '^[0-9a-f]{64}$'),
 digest text NOT NULL CHECK(digest ~ '^[0-9a-f]{64}$'),
 canonical_json text NOT NULL CHECK(octet_length(canonical_json)<=1048576),
 claimed_at timestamptz NOT NULL,
 PRIMARY KEY(tenant_id,branch_id,claim_request_id), UNIQUE(tenant_id,branch_id,claim_id),
 UNIQUE(tenant_id,branch_id,order_id,send_part_id), UNIQUE(tenant_id,branch_id,evidence_id),
 FOREIGN KEY(tenant_id,branch_id,evidence_id) REFERENCES catalog_owner_evidence(tenant_id,branch_id,evidence_id)
);
CREATE TABLE catalog_evidence_audit (
 tenant_id uuid NOT NULL, branch_id uuid NOT NULL, audit_id uuid NOT NULL,
 request_id uuid NOT NULL, action text NOT NULL CHECK(action IN ('CAPTURED','CLAIMED','REJECTED')),
 principal_id uuid, credential_id text, grant_revision text,
 occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(tenant_id,branch_id,audit_id),
 FOREIGN KEY(tenant_id,branch_id,request_id) REFERENCES catalog_evidence_requests(tenant_id,branch_id,request_id)
);
CREATE INDEX idx_catalog_evidence_pending ON catalog_evidence_requests(tenant_id,branch_id,received_at) WHERE state='RECEIVED';
CREATE INDEX idx_catalog_evidence_expiry ON catalog_owner_evidence(tenant_id,branch_id,expires_at);

CREATE FUNCTION catalog_evidence_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Immutable US18 evidence history' USING ERRCODE='23514'; END $$;
CREATE FUNCTION catalog_evidence_request_transition() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Immutable US18 request' USING ERRCODE='23514'; END IF;
 IF OLD.state<>'RECEIVED' OR NEW.state='RECEIVED'
 OR ROW(NEW.tenant_id,NEW.branch_id,NEW.request_id,NEW.request_hash,NEW.canonical_request,NEW.received_at)
 IS DISTINCT FROM ROW(OLD.tenant_id,OLD.branch_id,OLD.request_id,OLD.request_hash,OLD.canonical_request,OLD.received_at)
 THEN RAISE EXCEPTION 'Invalid US18 request transition' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER catalog_request_transition BEFORE UPDATE OR DELETE ON catalog_evidence_requests
 FOR EACH ROW EXECUTE FUNCTION catalog_evidence_request_transition();
DO $$ DECLARE t text; BEGIN
 FOREACH t IN ARRAY ARRAY['catalog_evidence_requests','catalog_owner_evidence','catalog_evidence_claims','catalog_evidence_audit'] LOOP
  EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',t);
  EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',t);
  EXECUTE format('CREATE POLICY evidence_scope ON %I USING (tenant_id=nullif(current_setting(''bf.evidence_tenant'',true),'''')::uuid AND branch_id=nullif(current_setting(''bf.evidence_branch'',true),'''')::uuid) WITH CHECK (tenant_id=nullif(current_setting(''bf.evidence_tenant'',true),'''')::uuid AND branch_id=nullif(current_setting(''bf.evidence_branch'',true),'''')::uuid)',t);
  EXECUTE format('CREATE TRIGGER evidence_no_truncate BEFORE TRUNCATE ON %I FOR EACH STATEMENT EXECUTE FUNCTION catalog_evidence_immutable()',t);
  IF t<>'catalog_evidence_requests' THEN
   EXECUTE format('CREATE TRIGGER evidence_immutable BEFORE UPDATE OR DELETE ON %I FOR EACH ROW EXECUTE FUNCTION catalog_evidence_immutable()',t);
  END IF;
 END LOOP;
END $$;
