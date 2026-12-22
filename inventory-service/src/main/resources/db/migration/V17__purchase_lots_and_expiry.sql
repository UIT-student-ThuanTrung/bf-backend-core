ALTER TABLE purchase_receipt_lines ADD COLUMN lot_code varchar(80), ADD COLUMN expiry_date date;
ALTER TABLE purchase_receipt_lines ADD CONSTRAINT valid_purchase_lot CHECK (
    (lot_code IS NULL AND expiry_date IS NULL) OR
    (lot_code IS NOT NULL AND btrim(lot_code) <> '' AND expiry_date IS NOT NULL));

CREATE TABLE purchase_lots (
    tenant_id uuid NOT NULL, branch_id uuid NOT NULL, ingredient_id uuid NOT NULL,
    lot_id uuid PRIMARY KEY, lot_code varchar(80) NOT NULL, received_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL, received numeric(12,3) NOT NULL CHECK(received>0),
    remaining numeric(12,3) NOT NULL CHECK(remaining BETWEEN 0 AND received),
    voided boolean NOT NULL DEFAULT false,
    UNIQUE(tenant_id,branch_id,lot_id),
    FOREIGN KEY (tenant_id,lot_id) REFERENCES purchase_receipt_lines(tenant_id,line_id)
);
CREATE INDEX purchase_fefo ON purchase_lots(tenant_id,branch_id,ingredient_id,expires_at,lot_id);
CREATE TABLE purchase_allocations (
    tenant_id uuid NOT NULL, branch_id uuid NOT NULL, lot_id uuid NOT NULL, line_id uuid NOT NULL,
    quantity numeric(12,3) NOT NULL CHECK(quantity>0), PRIMARY KEY(line_id,lot_id),
    FOREIGN KEY(tenant_id,branch_id,lot_id) REFERENCES purchase_lots(tenant_id,branch_id,lot_id),
    FOREIGN KEY(tenant_id,branch_id,line_id) REFERENCES inventory_processing_lines(tenant_id,branch_id,line_id)
);
CREATE TABLE expiry_requests (
    tenant_id uuid NOT NULL, branch_id uuid NOT NULL, request_id uuid NOT NULL,
    lot_id uuid NOT NULL, quantity numeric(12,3) NOT NULL CHECK(quantity>0),
    reason varchar(250) NOT NULL CHECK(btrim(reason)<>''), requested_by uuid NOT NULL,
    requested_at timestamptz NOT NULL DEFAULT now(),
    status varchar(10) NOT NULL DEFAULT 'PENDING' CHECK(status IN ('PENDING','APPROVED','REJECTED')),
    decided_by uuid, decided_at timestamptz, document_id uuid,
    PRIMARY KEY(tenant_id,branch_id,request_id),
    CHECK ((status='APPROVED')=(document_id IS NOT NULL)),
    FOREIGN KEY(tenant_id,branch_id,document_id) REFERENCES inventory_processing_documents(tenant_id,branch_id,document_id)
);
CREATE UNIQUE INDEX one_pending_expiry ON expiry_requests(tenant_id,branch_id,lot_id) WHERE status='PENDING';
DO $$ DECLARE tab TEXT; BEGIN
    FOREACH tab IN ARRAY ARRAY['purchase_lots','purchase_allocations','expiry_requests'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',tab);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',tab);
        EXECUTE format('CREATE POLICY expiry_scope ON %I USING
            (tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid
             AND branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid)',tab);
    END LOOP;
END; $$;
