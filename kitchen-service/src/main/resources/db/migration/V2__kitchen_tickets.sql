CREATE TABLE IF NOT EXISTS kitchen_inbox (
    event_id UUID PRIMARY KEY,
    order_id UUID NOT NULL,
    batch_id UUID NOT NULL,
    ticket_id UUID NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS kitchen_tickets (
    ticket_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    order_id UUID NOT NULL,
    batch_id UUID NOT NULL,
    prep_area_id UUID NOT NULL,
    order_type VARCHAR(20) NOT NULL DEFAULT 'DINE_IN',
    queue_no VARCHAR(10),
    business_date DATE,
    status VARCHAR(20) NOT NULL DEFAULT 'QUEUED',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_kitchen_ticket_status CHECK (status IN ('QUEUED', 'IN_PROGRESS', 'DONE', 'SERVED', 'CANCELLED'))
);

CREATE TABLE IF NOT EXISTS kitchen_ticket_items (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    ticket_id UUID NOT NULL REFERENCES kitchen_tickets(ticket_id) ON DELETE CASCADE,
    part_id UUID NOT NULL,
    order_item_id UUID NOT NULL,
    quantity INT NOT NULL CHECK (quantity > 0),
    note VARCHAR(255),
    references_json JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_kitchen_tickets_tenant_branch ON kitchen_tickets(tenant_id, branch_id);
CREATE INDEX IF NOT EXISTS idx_kitchen_tickets_order ON kitchen_tickets(order_id);
CREATE INDEX IF NOT EXISTS idx_kitchen_tickets_prep_area_status ON kitchen_tickets(prep_area_id, status);
CREATE INDEX IF NOT EXISTS idx_kitchen_ticket_items_ticket ON kitchen_ticket_items(ticket_id);
