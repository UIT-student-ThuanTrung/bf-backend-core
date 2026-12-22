ALTER TABLE order_operations
    ADD COLUMN discarded_by uuid,
    ADD COLUMN discard_reason varchar(250),
    ADD CONSTRAINT draft_discard_details CHECK (
        (discarded_by IS NULL AND discard_reason IS NULL)
        OR (discarded_by IS NOT NULL AND discard_reason IS NOT NULL AND btrim(discard_reason) <> '')
    );
CREATE INDEX order_discard_lookup ON order_operations (tenant_id, branch_id, order_id);
