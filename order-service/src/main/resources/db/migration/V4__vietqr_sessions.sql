ALTER TABLE order_payments ALTER COLUMN transaction_reference TYPE varchar(128);

CREATE TABLE order_vietqr_sessions (
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    reference varchar(13) NOT NULL,
    order_id uuid NOT NULL,
    order_version integer NOT NULL,
    request_key varchar(128) NOT NULL,
    actor_id uuid NOT NULL,
    actor_role varchar(24) NOT NULL,
    amount bigint NOT NULL CHECK (amount > 0),
    bank_account varchar(34) NOT NULL,
    callback_account varchar(34),
    qr_code varchar(2048) NOT NULL,
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    status varchar(16) NOT NULL CHECK (status IN ('PENDING', 'PAID', 'CANCELED', 'EXPIRED', 'REVIEW')),
    PRIMARY KEY (tenant_id, branch_id, reference),
    UNIQUE (reference),
    FOREIGN KEY (tenant_id, branch_id, order_id) REFERENCES orders (tenant_id, branch_id, order_id)
);
CREATE UNIQUE INDEX order_vietqr_active ON order_vietqr_sessions (tenant_id, branch_id, order_id)
    WHERE status = 'PENDING';

CREATE TABLE order_vietqr_requests (
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    order_id uuid NOT NULL,
    request_key varchar(128) NOT NULL,
    reference varchar(13) NOT NULL,
    PRIMARY KEY (tenant_id, branch_id, order_id, request_key),
    FOREIGN KEY (tenant_id, branch_id, reference) REFERENCES order_vietqr_sessions (tenant_id, branch_id, reference)
);

CREATE TABLE order_vietqr_transfers (
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    transaction_id varchar(128) NOT NULL,
    reference varchar(13) NOT NULL,
    bank_account varchar(34) NOT NULL,
    amount bigint NOT NULL CHECK (amount > 0),
    occurred_at timestamptz NOT NULL,
    status varchar(32) NOT NULL,
    reviewed_by uuid,
    review_reason varchar(255),
    reviewed_at timestamptz,
    PRIMARY KEY (tenant_id, branch_id, transaction_id),
    FOREIGN KEY (tenant_id, branch_id, reference) REFERENCES order_vietqr_sessions (tenant_id, branch_id, reference)
);

DO $$
DECLARE relation text;
BEGIN
    FOREACH relation IN ARRAY ARRAY['order_vietqr_sessions', 'order_vietqr_requests', 'order_vietqr_transfers'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', relation);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', relation);
        EXECUTE format('CREATE POLICY order_scope ON %I USING (
            tenant_id = nullif(current_setting(''app.tenant_id'', true), '''')::uuid AND
            branch_id = nullif(current_setting(''app.branch_id'', true), '''')::uuid)
            WITH CHECK (
            tenant_id = nullif(current_setting(''app.tenant_id'', true), '''')::uuid AND
            branch_id = nullif(current_setting(''app.branch_id'', true), '''')::uuid)', relation);
    END LOOP;
END $$;
