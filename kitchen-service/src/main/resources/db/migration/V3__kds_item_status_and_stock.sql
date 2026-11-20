ALTER TABLE kitchen_tickets ADD COLUMN IF NOT EXISTS printed_at TIMESTAMPTZ;

ALTER TABLE kitchen_ticket_items ADD COLUMN IF NOT EXISTS status VARCHAR(20) NOT NULL DEFAULT 'QUEUED';
ALTER TABLE kitchen_ticket_items ADD COLUMN IF NOT EXISTS item_name VARCHAR(255);

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'chk_kitchen_ticket_item_status'
    ) THEN
        ALTER TABLE kitchen_ticket_items
            ADD CONSTRAINT chk_kitchen_ticket_item_status CHECK (status IN ('QUEUED', 'IN_PROGRESS', 'DONE', 'CANCELLED'));
    END IF;
END $$;

CREATE TABLE IF NOT EXISTS branch_out_of_stock_products (
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    product_id UUID NOT NULL,
    product_name VARCHAR(255),
    reason VARCHAR(255),
    reported_by UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant_id, branch_id, product_id)
);

CREATE INDEX IF NOT EXISTS idx_branch_out_of_stock_branch ON branch_out_of_stock_products(tenant_id, branch_id);
