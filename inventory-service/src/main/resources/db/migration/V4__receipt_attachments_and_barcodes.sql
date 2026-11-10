ALTER TABLE ingredients ADD COLUMN barcode VARCHAR(40);
CREATE UNIQUE INDEX ingredient_barcode_unique ON ingredients(tenant_id,barcode) WHERE barcode IS NOT NULL;
CREATE TABLE receipt_attachments (
    attachment_id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL,
    content_type VARCHAR(20) NOT NULL CHECK(content_type IN ('image/jpeg','image/png')),
    sha256 VARCHAR(64) NOT NULL, byte_length INT NOT NULL CHECK(byte_length>0 AND byte_length<=5242880),
    created_by UUID NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(tenant_id,branch_id,attachment_id)
);
ALTER TABLE purchase_receipts ADD COLUMN invoice_attachment_id UUID;
ALTER TABLE purchase_receipts ADD FOREIGN KEY(tenant_id,branch_id,invoice_attachment_id) REFERENCES receipt_attachments(tenant_id,branch_id,attachment_id);
ALTER TABLE receipt_attachments ENABLE ROW LEVEL SECURITY;
ALTER TABLE receipt_attachments FORCE ROW LEVEL SECURITY;
CREATE POLICY attachment_scope ON receipt_attachments USING(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid) WITH CHECK(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid);
