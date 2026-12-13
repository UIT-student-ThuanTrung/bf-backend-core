-- Sent items keep their immutable preparation origin and original part references.
ALTER TABLE order_items
    ADD COLUMN billing_order_id uuid,
    ADD COLUMN table_revision bigint NOT NULL DEFAULT 0,
    ADD CONSTRAINT item_billing_order_fk FOREIGN KEY (tenant_id,branch_id,billing_order_id)
        REFERENCES orders (tenant_id,branch_id,order_id);
ALTER TABLE order_operations ADD COLUMN table_action jsonb;

-- UC-14 permits reassignment of a live dine-in table only.
CREATE OR REPLACE FUNCTION order_guard_queue_identity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF ROW(NEW.order_type,NEW.queue_no,NEW.business_date,NEW.queue_context)
       IS DISTINCT FROM ROW(OLD.order_type,OLD.queue_no,OLD.business_date,OLD.queue_context)
       OR (NEW.table_id IS DISTINCT FROM OLD.table_id AND NOT (
           OLD.order_type='DINE_IN' AND OLD.holds_table AND NEW.holds_table
           AND OLD.status IN ('DRAFT','PENDING') AND NEW.status=OLD.status
           AND OLD.completed_at IS NULL AND NEW.completed_at IS NULL))
       OR OLD.completed_at IS NOT NULL AND NEW.completed_at IS DISTINCT FROM OLD.completed_at THEN
        RAISE EXCEPTION 'Order queue identity/completion is immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
