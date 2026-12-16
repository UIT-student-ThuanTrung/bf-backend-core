CREATE TABLE order_refund_approval_uses (
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    approval_id uuid NOT NULL,
    order_id uuid NOT NULL,
    version integer NOT NULL CHECK (version > 0),
    device_id uuid NOT NULL,
    requester_id uuid NOT NULL,
    approver_id uuid NOT NULL CHECK (approver_id <> requester_id),
    fingerprint varchar(64) NOT NULL CHECK (fingerprint ~ '^[0-9a-f]{64}$'),
    approved_at timestamptz NOT NULL,
    consumed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id,branch_id,approval_id)
);

ALTER TABLE order_refund_approval_uses ENABLE ROW LEVEL SECURITY;
ALTER TABLE order_refund_approval_uses FORCE ROW LEVEL SECURITY;
CREATE POLICY order_scope ON order_refund_approval_uses USING (
    tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid
    AND branch_id = NULLIF(current_setting('app.branch_id', true), '')::uuid
) WITH CHECK (
    tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid
    AND branch_id = NULLIF(current_setting('app.branch_id', true), '')::uuid
);

CREATE FUNCTION order_immutable_refund_approval() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Refund approval audit is immutable';
END;
$$;

CREATE TRIGGER order_refund_approval_immutable BEFORE UPDATE OR DELETE ON order_refund_approval_uses
FOR EACH ROW EXECUTE FUNCTION order_immutable_refund_approval();
