-- Additive US-52 support. Existing immutable ledger rows are never rewritten.
ALTER TABLE cashbook_entries DROP CONSTRAINT cashbook_entries_source_type_check;
ALTER TABLE cashbook_entries ADD CONSTRAINT cashbook_entries_source_type_check
    CHECK (source_type IN ('RECEIPT_PAYMENT','ORDER_PAYMENT','ORDER_REFUND','MANUAL'));
ALTER TABLE cashbook_entries ADD COLUMN category VARCHAR(40);
ALTER TABLE cashbook_entries ADD COLUMN note VARCHAR(1000);
ALTER TABLE cashbook_entries ADD COLUMN created_by UUID;
ALTER TABLE cashbook_entries ADD COLUMN content_hash VARCHAR(64);
ALTER TABLE cashbook_entries ADD CONSTRAINT manual_cashbook_metadata CHECK
    (source_type <> 'MANUAL' OR (category IS NOT NULL AND btrim(category) <> ''
      AND created_by IS NOT NULL AND content_hash ~ '^[0-9a-f]{64}$'));
CREATE INDEX cashbook_scope_time ON cashbook_entries(tenant_id, branch_id, created_at DESC, entry_id DESC);
CREATE TABLE cashbook_attachments (
    entry_id BIGINT PRIMARY KEY REFERENCES cashbook_entries(entry_id),
    tenant_id UUID NOT NULL, branch_id UUID NOT NULL,
    content_type VARCHAR(10) NOT NULL CHECK(content_type IN ('image/png','image/jpeg')),
    content BYTEA NOT NULL CHECK(octet_length(content) BETWEEN 1 AND 4194304)
);
ALTER TABLE cashbook_attachments ENABLE ROW LEVEL SECURITY;
ALTER TABLE cashbook_attachments FORCE ROW LEVEL SECURITY;
CREATE POLICY cashbook_attachment_scope ON cashbook_attachments
    USING(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid
      AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid)
    WITH CHECK(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid
      AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid);
CREATE TRIGGER immutable_cashbook_attachment BEFORE UPDATE OR DELETE ON cashbook_attachments
    FOR EACH ROW EXECUTE FUNCTION reject_cashbook_change();
