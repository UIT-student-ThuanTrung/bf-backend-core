CREATE TABLE inventory_outbox_audit (
    audit_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL,
    event_id UUID NOT NULL REFERENCES inventory_receipt_outbox(event_id), action VARCHAR(16) NOT NULL,
    actor_id UUID, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
ALTER TABLE inventory_outbox_audit ENABLE ROW LEVEL SECURITY;
ALTER TABLE inventory_outbox_audit FORCE ROW LEVEL SECURITY;
CREATE POLICY outbox_audit_scope ON inventory_outbox_audit USING(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid) WITH CHECK(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid);
CREATE TRIGGER immutable_outbox_audit BEFORE UPDATE OR DELETE ON inventory_outbox_audit FOR EACH ROW EXECUTE FUNCTION reject_inventory_history_change();
