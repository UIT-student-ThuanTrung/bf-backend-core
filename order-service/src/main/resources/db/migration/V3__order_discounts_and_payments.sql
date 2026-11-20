ALTER TABLE order_outbox DROP CONSTRAINT order_outbox_target_check;
ALTER TABLE order_outbox ADD CONSTRAINT order_outbox_target_check CHECK (target IN ('TABLE','KITCHEN','CASHFLOW'));

CREATE TABLE order_discounts (
    order_id uuid NOT NULL,
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    discount_type varchar(10) NOT NULL CHECK (discount_type IN ('PERCENT', 'AMOUNT')),
    requested_value numeric(14,2) NOT NULL CHECK (requested_value >= 0),
    reason varchar(200) NOT NULL,
    basis numeric(14,0) NOT NULL CHECK (basis >= 0),
    amount_before_clamp numeric(14,0) NOT NULL CHECK (amount_before_clamp >= 0),
    applied_amount numeric(14,0) NOT NULL CHECK (applied_amount >= 0),
    clamped boolean NOT NULL DEFAULT false,
    created_by uuid NOT NULL,
    created_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, branch_id, order_id),
    FOREIGN KEY (tenant_id, branch_id, order_id) REFERENCES orders (tenant_id, branch_id, order_id)
);

CREATE TABLE order_line_discounts (
    order_item_id uuid NOT NULL,
    order_id uuid NOT NULL,
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    discount_type varchar(10) NOT NULL CHECK (discount_type IN ('PERCENT', 'AMOUNT')),
    requested_value numeric(14,2) NOT NULL CHECK (requested_value >= 0),
    reason varchar(200) NOT NULL,
    basis numeric(14,0) NOT NULL CHECK (basis >= 0),
    amount_before_clamp numeric(14,0) NOT NULL CHECK (amount_before_clamp >= 0),
    applied_amount numeric(14,0) NOT NULL CHECK (applied_amount >= 0),
    allocated_order_discount numeric(14,0) NOT NULL DEFAULT 0 CHECK (allocated_order_discount >= 0),
    total_discount numeric(14,0) NOT NULL CHECK (total_discount >= 0),
    remaining_gross numeric(14,0) NOT NULL CHECK (remaining_gross >= 0),
    clamped boolean NOT NULL DEFAULT false,
    created_by uuid NOT NULL,
    created_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, branch_id, order_item_id),
    FOREIGN KEY (tenant_id, branch_id, order_id) REFERENCES orders (tenant_id, branch_id, order_id),
    FOREIGN KEY (tenant_id, branch_id, order_id, order_item_id) REFERENCES order_items (tenant_id, branch_id, order_id, order_item_id)
);

CREATE TABLE order_service_fees (
    order_id uuid NOT NULL,
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    mode varchar(16) NOT NULL CHECK (mode IN ('DISABLED', 'UNAVAILABLE', 'ENABLED')),
    policy_version varchar(64),
    rate numeric(10,2),
    basis numeric(14,0),
    basis_label varchar(64),
    amount numeric(14,0) NOT NULL DEFAULT 0 CHECK (amount >= 0),
    applied_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, branch_id, order_id),
    FOREIGN KEY (tenant_id, branch_id, order_id) REFERENCES orders (tenant_id, branch_id, order_id)
);

CREATE TABLE order_payments (
    payment_id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    order_id uuid NOT NULL,
    payment_method varchar(24) NOT NULL CHECK (payment_method IN ('CASH', 'VIETQR', 'CARD', 'OTHER')),
    amount numeric(14,0) NOT NULL CHECK (amount > 0),
    status varchar(24) NOT NULL CHECK (status IN ('PENDING', 'COMPLETED', 'FAILED')),
    transaction_reference varchar(100),
    paid_by uuid NOT NULL,
    paid_at timestamptz NOT NULL,
    UNIQUE (tenant_id, branch_id, payment_id),
    FOREIGN KEY (tenant_id, branch_id, order_id) REFERENCES orders (tenant_id, branch_id, order_id)
);
CREATE INDEX order_payments_order_idx ON order_payments (tenant_id, branch_id, order_id);

DO $$
DECLARE table_name text;
BEGIN
    FOREACH table_name IN ARRAY ARRAY['order_discounts','order_line_discounts','order_service_fees','order_payments'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', table_name);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', table_name);
        EXECUTE format('CREATE POLICY order_scope ON %I USING (
            tenant_id = nullif(current_setting(''app.tenant_id'', true), '''')::uuid AND
            branch_id = nullif(current_setting(''app.branch_id'', true), '''')::uuid)
            WITH CHECK (
            tenant_id = nullif(current_setting(''app.tenant_id'', true), '''')::uuid AND
            branch_id = nullif(current_setting(''app.branch_id'', true), '''')::uuid)', table_name);
    END LOOP;
END $$;
