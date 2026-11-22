-- V2: Initialize schema for kitchen tickets, order item tracking and status transitions (US-11, EP04)

CREATE TABLE IF NOT EXISTS kitchen_tickets (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    order_id UUID NOT NULL,
    batch_id UUID NOT NULL,
    prep_area_id UUID NOT NULL REFERENCES prep_areas(id) ON DELETE RESTRICT,
    event_id UUID NOT NULL,
    ticket_number VARCHAR(30) NOT NULL,
    order_type VARCHAR(20) NOT NULL DEFAULT 'DINE_IN',
    table_id UUID,
    table_name VARCHAR(50),
    queue_no VARCHAR(30),
    status VARCHAR(20) NOT NULL DEFAULT 'QUEUED',
    warning_threshold_minutes INTEGER NOT NULL DEFAULT 15,
    received_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at TIMESTAMP WITH TIME ZONE,
    completed_at TIMESTAMP WITH TIME ZONE,
    served_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_kitchen_ticket_event UNIQUE (tenant_id, branch_id, event_id)
);

CREATE TABLE IF NOT EXISTS kitchen_ticket_items (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    ticket_id UUID NOT NULL REFERENCES kitchen_tickets(id) ON DELETE CASCADE,
    order_id UUID NOT NULL,
    order_item_id UUID NOT NULL,
    product_name VARCHAR(150) NOT NULL,
    variant_id UUID NOT NULL,
    variant_name VARCHAR(100),
    quantity INTEGER NOT NULL DEFAULT 1,
    options_summary TEXT,
    options_json JSONB,
    note VARCHAR(255),
    status VARCHAR(20) NOT NULL DEFAULT 'QUEUED',
    previous_status VARCHAR(20),
    last_status_changed_at TIMESTAMP WITH TIME ZONE,
    received_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at TIMESTAMP WITH TIME ZONE,
    completed_at TIMESTAMP WITH TIME ZONE,
    served_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_kitchen_ticket_order_item UNIQUE (tenant_id, branch_id, ticket_id, order_item_id)
);

CREATE TABLE IF NOT EXISTS kitchen_status_history (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    ticket_item_id UUID NOT NULL REFERENCES kitchen_ticket_items(id) ON DELETE CASCADE,
    from_status VARCHAR(20) NOT NULL,
    to_status VARCHAR(20) NOT NULL,
    actor_id UUID NOT NULL,
    actor_name VARCHAR(100),
    is_undo BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_kitchen_tickets_tenant_branch ON kitchen_tickets(tenant_id, branch_id);
CREATE INDEX IF NOT EXISTS idx_kitchen_tickets_prep_area_status ON kitchen_tickets(tenant_id, branch_id, prep_area_id, status);
CREATE INDEX IF NOT EXISTS idx_kitchen_tickets_order ON kitchen_tickets(tenant_id, branch_id, order_id);
CREATE INDEX IF NOT EXISTS idx_kitchen_ticket_items_ticket ON kitchen_ticket_items(tenant_id, branch_id, ticket_id);
CREATE INDEX IF NOT EXISTS idx_kitchen_ticket_items_status ON kitchen_ticket_items(tenant_id, branch_id, status);
CREATE INDEX IF NOT EXISTS idx_kitchen_status_history_item ON kitchen_status_history(tenant_id, branch_id, ticket_item_id);
