ALTER TABLE order_outbox DROP CONSTRAINT IF EXISTS order_outbox_target_check;
ALTER TABLE order_outbox ADD CONSTRAINT order_outbox_target_check
    CHECK (target IN ('TABLE', 'KITCHEN', 'CASHFLOW', 'INVENTORY'));

CREATE TABLE order_refunds (
    refund_id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    order_id uuid NOT NULL,
    shift_id uuid NOT NULL,
    payment_method varchar(24) NOT NULL CHECK (payment_method IN ('CASH', 'VIETQR', 'CARD', 'OTHER')),
    amount numeric(14,0) NOT NULL CHECK (amount > 0),
    reason varchar(500) NOT NULL,
    refunded_by uuid NOT NULL,
    refunded_at timestamptz NOT NULL,
    UNIQUE (tenant_id, branch_id, refund_id),
    FOREIGN KEY (tenant_id, branch_id, order_id) REFERENCES orders (tenant_id, branch_id, order_id)
);
CREATE INDEX order_refunds_scope ON order_refunds (tenant_id, branch_id, order_id);

ALTER TABLE order_refunds ENABLE ROW LEVEL SECURITY;
ALTER TABLE order_refunds FORCE ROW LEVEL SECURITY;
CREATE POLICY order_scope ON order_refunds
    USING (
        tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid AND
        branch_id = nullif(current_setting('app.branch_id', true), '')::uuid)
    WITH CHECK (
        tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid AND
        branch_id = nullif(current_setting('app.branch_id', true), '')::uuid);
