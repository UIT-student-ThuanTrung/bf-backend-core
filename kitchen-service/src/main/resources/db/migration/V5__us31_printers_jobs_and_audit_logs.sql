-- V5: US-31 POS & Kitchen Printing Infrastructure (branch_printers, print_jobs, print_audit_logs)

CREATE TABLE IF NOT EXISTS branch_printers (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    name VARCHAR(60) NOT NULL,
    role VARCHAR(30) NOT NULL, -- CASHIER_RECEIPT, KITCHEN, BAR, CUP_LABEL
    prep_area_id UUID REFERENCES prep_areas(id) ON DELETE SET NULL,
    connection_type VARCHAR(20) NOT NULL DEFAULT 'LAN', -- LAN, USB, BLUETOOTH
    ip_address VARCHAR(45),
    port INTEGER DEFAULT 9100,
    device_identifier VARCHAR(120), -- USB VID:PID / Bluetooth MAC / OS Printer Name
    paper_width VARCHAR(20) NOT NULL DEFAULT 'MM_80', -- MM_58, MM_80, LABEL_40X30, LABEL_50X30
    command_protocol VARCHAR(20) NOT NULL DEFAULT 'ESC_POS', -- ESC_POS, TSPL, ZPL, HTML
    cash_drawer_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    default_copies INTEGER NOT NULL DEFAULT 1,
    fallback_printer_id UUID REFERENCES branch_printers(id) ON DELETE SET NULL,
    auto_failover BOOLEAN NOT NULL DEFAULT FALSE,
    health_status VARCHAR(20) NOT NULL DEFAULT 'ONLINE', -- ONLINE, OFFLINE, PAPER_OUT, COVER_OPEN, ERROR
    last_error_at TIMESTAMPTZ,
    last_error_message VARCHAR(255),
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_branch_printer_name UNIQUE (tenant_id, branch_id, name)
);

CREATE TABLE IF NOT EXISTS print_jobs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    printer_id UUID REFERENCES branch_printers(id) ON DELETE SET NULL,
    original_printer_id UUID REFERENCES branch_printers(id) ON DELETE SET NULL,
    document_type VARCHAR(30) NOT NULL, -- KITCHEN_TICKET, CUP_LABEL, PRE_BILL, RECEIPT, CASH_DRAWER, TEST_PAGE
    reference_id UUID,
    order_id UUID,
    copy_number INTEGER NOT NULL DEFAULT 1,
    is_reprint BOOLEAN NOT NULL DEFAULT FALSE,
    open_cash_drawer BOOLEAN NOT NULL DEFAULT FALSE,
    status VARCHAR(20) NOT NULL DEFAULT 'QUEUED', -- QUEUED, DISPATCHING, PRINTED, FAILED, REROUTED, CANCELLED
    retry_count INTEGER NOT NULL DEFAULT 0,
    error_code VARCHAR(60),
    error_message VARCHAR(255),
    render_model_json JSONB,
    plain_text_content TEXT,
    html_content TEXT,
    raw_command_base64 TEXT,
    requested_by UUID,
    reprint_reason VARCHAR(255),
    claimed_by_device VARCHAR(100),
    dispatched_at TIMESTAMPTZ,
    printed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS print_audit_logs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    print_job_id UUID REFERENCES print_jobs(id) ON DELETE SET NULL,
    printer_id UUID REFERENCES branch_printers(id) ON DELETE SET NULL,
    document_type VARCHAR(30) NOT NULL,
    reference_id UUID,
    action VARCHAR(30) NOT NULL, -- CREATED, CLAIMED, PRINTED, REPRINTED, FAILED, RETRIED, REROUTED, CANCELLED, DRAWER_OPENED
    copy_number INTEGER NOT NULL DEFAULT 1,
    actor_id UUID,
    actor_name VARCHAR(100),
    reason VARCHAR(255),
    metadata_json JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_branch_printers_scope
    ON branch_printers (tenant_id, branch_id, role, is_active);

CREATE INDEX IF NOT EXISTS idx_branch_printers_prep_area
    ON branch_printers (tenant_id, branch_id, prep_area_id)
    WHERE is_active = TRUE;

CREATE INDEX IF NOT EXISTS idx_print_jobs_queue
    ON print_jobs (tenant_id, branch_id, status, created_at ASC);

CREATE INDEX IF NOT EXISTS idx_print_jobs_reprint_lookup
    ON print_jobs (tenant_id, branch_id, document_type, reference_id, status);

CREATE INDEX IF NOT EXISTS idx_print_audit_logs_search
    ON print_audit_logs (tenant_id, branch_id, created_at DESC);
