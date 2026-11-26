-- V4: US-10 KDS Area Ticket Reception, Disconnect Sync, Cancel/Modify Alerts (US-29) & Fallback Print Tracking

ALTER TABLE kitchen_tickets
    ADD COLUMN IF NOT EXISTS order_code VARCHAR(40),
    ADD COLUMN IF NOT EXISTS sequence_no BIGINT,
    ADD COLUMN IF NOT EXISTS fallback_print_triggered BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS has_unacknowledged_alert BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE kitchen_ticket_items
    ADD COLUMN IF NOT EXISTS cancel_reason VARCHAR(255),
    ADD COLUMN IF NOT EXISTS cancelled_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS is_modified BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS modification_summary TEXT,
    ADD COLUMN IF NOT EXISTS modified_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS alert_acknowledged_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS alert_acknowledged_by UUID;

CREATE INDEX IF NOT EXISTS idx_kitchen_tickets_sync
    ON kitchen_tickets (tenant_id, branch_id, prep_area_id, status, received_at ASC);

CREATE INDEX IF NOT EXISTS idx_kitchen_tickets_alerts
    ON kitchen_tickets (tenant_id, branch_id, prep_area_id, has_unacknowledged_alert)
    WHERE has_unacknowledged_alert = TRUE;
