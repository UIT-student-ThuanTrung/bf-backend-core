-- V3: Add kitchen_inbox, print tracking, and receiver metadata (US-10, US-31)

CREATE TABLE IF NOT EXISTS kitchen_inbox (
    event_id UUID PRIMARY KEY,
    order_id UUID NOT NULL,
    batch_id UUID NOT NULL,
    ticket_id UUID NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE kitchen_tickets ADD COLUMN IF NOT EXISTS business_date DATE;
ALTER TABLE kitchen_tickets ADD COLUMN IF NOT EXISTS printed_at TIMESTAMPTZ;
ALTER TABLE kitchen_tickets ALTER COLUMN event_id DROP NOT NULL;
ALTER TABLE kitchen_tickets ALTER COLUMN ticket_number DROP NOT NULL;

ALTER TABLE kitchen_ticket_items ADD COLUMN IF NOT EXISTS part_id UUID;
ALTER TABLE kitchen_ticket_items ADD COLUMN IF NOT EXISTS references_json JSONB;
ALTER TABLE kitchen_ticket_items ALTER COLUMN variant_id DROP NOT NULL;
ALTER TABLE kitchen_ticket_items ALTER COLUMN order_id DROP NOT NULL;
