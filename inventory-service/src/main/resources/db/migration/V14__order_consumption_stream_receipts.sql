-- Enrollment is separate from receipt processing. An empty registry enables no stream.
CREATE TABLE inventory_order_consumption_streams (
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    source_epoch UUID NOT NULL,
    certification_reference VARCHAR(500) NOT NULL CHECK (btrim(certification_reference) <> ''),
    applied_through BIGINT NOT NULL DEFAULT 0 CHECK (applied_through >= 0),
    PRIMARY KEY (tenant_id, branch_id)
);

CREATE TABLE inventory_order_consumption_receipts (
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    source_epoch UUID NOT NULL,
    source_sequence BIGINT NOT NULL CHECK (source_sequence > 0),
    source_event_id UUID NOT NULL,
    source_part_id UUID NOT NULL,
    document_id UUID NOT NULL,
    fingerprint VARCHAR(64) NOT NULL,
    PRIMARY KEY (tenant_id, branch_id, source_epoch, source_sequence),
    UNIQUE (tenant_id, branch_id, source_event_id),
    UNIQUE (tenant_id, branch_id, source_part_id),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES inventory_order_consumption_streams (tenant_id, branch_id),
    FOREIGN KEY (tenant_id, branch_id, document_id) REFERENCES inventory_processing_documents (tenant_id, branch_id, document_id)
);

DO $$ DECLARE tab TEXT; BEGIN
    FOREACH tab IN ARRAY ARRAY['inventory_order_consumption_streams', 'inventory_order_consumption_receipts'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', tab);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', tab);
        EXECUTE format('CREATE POLICY tenant_isolation ON %I USING(tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid) WITH CHECK(tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid)', tab);
        EXECUTE format('CREATE POLICY branch_isolation ON %I AS RESTRICTIVE USING(branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid) WITH CHECK(branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid)', tab);
    END LOOP;
END; $$;

CREATE TRIGGER immutable_order_consumption_receipt BEFORE UPDATE OR DELETE ON inventory_order_consumption_receipts
    FOR EACH ROW EXECUTE FUNCTION reject_inventory_history_change();
