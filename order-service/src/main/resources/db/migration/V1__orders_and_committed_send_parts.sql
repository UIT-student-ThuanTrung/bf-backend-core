CREATE TABLE orders (
    order_id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    shift_id uuid NOT NULL,
    table_id uuid NOT NULL,
    source varchar(24) NOT NULL CHECK (source IN ('POS','WAITER_TABLET')),
    status varchar(24) NOT NULL CHECK (status IN ('DRAFT','PENDING','PAID','PARTIALLY_REFUNDED','REFUNDED','CANCELLED')),
    holds_table boolean NOT NULL,
    claim_epoch bigint NOT NULL CHECK (claim_epoch > 0),
    version integer NOT NULL CHECK (version >= 0),
    created_by uuid NOT NULL,
    created_at timestamptz NOT NULL,
    paid_snapshot jsonb,
    UNIQUE (tenant_id, branch_id, order_id)
);
CREATE UNIQUE INDEX orders_active_table ON orders (tenant_id, branch_id, table_id) WHERE holds_table;
CREATE INDEX orders_scope ON orders (tenant_id, branch_id, created_at, order_id);

-- Retained between occupants: an old Order version cannot fence a new occupant.
CREATE TABLE order_table_epochs (
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    table_id uuid NOT NULL,
    epoch bigint NOT NULL CHECK (epoch >= 0),
    PRIMARY KEY (tenant_id, branch_id, table_id)
);

CREATE TABLE order_items (
    order_item_id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    order_id uuid NOT NULL,
    variant_id uuid NOT NULL,
    quantity integer NOT NULL CHECK (quantity >= 1),
    unit_price_snapshot numeric(12,0) NOT NULL CHECK (unit_price_snapshot >= 0),
    vat_rate numeric(4,2) NOT NULL CHECK (vat_rate IN (0,5,8,10)),
    quote jsonb NOT NULL,
    note varchar(200),
    status varchar(24) NOT NULL CHECK (status IN ('DRAFT','QUEUED','IN_PROGRESS','DONE','SERVED','CANCELLED')),
    created_by uuid NOT NULL,
    created_at timestamptz NOT NULL,
    UNIQUE (tenant_id, branch_id, order_id, order_item_id),
    FOREIGN KEY (tenant_id, branch_id, order_id) REFERENCES orders (tenant_id, branch_id, order_id)
);
CREATE INDEX order_items_scope ON order_items (tenant_id, branch_id, order_id);

CREATE TABLE order_send_batches (
    batch_id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    order_id uuid NOT NULL,
    committed_at timestamptz NOT NULL,
    financial_snapshot jsonb NOT NULL,
    UNIQUE (tenant_id, branch_id, order_id, batch_id),
    FOREIGN KEY (tenant_id, branch_id, order_id) REFERENCES orders (tenant_id, branch_id, order_id)
);
CREATE INDEX order_send_batches_scope ON order_send_batches (tenant_id, branch_id, order_id);

CREATE TABLE order_send_parts (
    part_id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    order_id uuid NOT NULL,
    batch_id uuid NOT NULL,
    order_item_id uuid NOT NULL,
    ticket_id uuid NOT NULL,
    prep_area_id uuid NOT NULL,
    quantity integer NOT NULL CHECK (quantity >= 1),
    recipe_reference_set jsonb NOT NULL,
    UNIQUE (tenant_id, branch_id, order_item_id),
    FOREIGN KEY (tenant_id, branch_id, order_id, batch_id)
        REFERENCES order_send_batches (tenant_id, branch_id, order_id, batch_id),
    FOREIGN KEY (tenant_id, branch_id, order_id, order_item_id)
        REFERENCES order_items (tenant_id, branch_id, order_id, order_item_id)
);
CREATE INDEX order_send_parts_scope ON order_send_parts (tenant_id, branch_id, order_id, batch_id);

CREATE TABLE order_operations (
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    idempotency_key varchar(64) NOT NULL,
    request_hash varchar(64) NOT NULL,
    order_id uuid NOT NULL,
    response jsonb NOT NULL,
    created_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, branch_id, idempotency_key),
    FOREIGN KEY (tenant_id, branch_id, order_id) REFERENCES orders (tenant_id, branch_id, order_id)
);

CREATE TABLE order_outbox (
    event_id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    order_id uuid NOT NULL,
    operation_id uuid,
    target varchar(24) NOT NULL CHECK (target IN ('TABLE','KITCHEN')),
    payload jsonb NOT NULL,
    actor_id uuid NOT NULL,
    actor_role varchar(24) NOT NULL,
    created_at timestamptz NOT NULL,
    acknowledged_at timestamptz,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    lease_until timestamptz,
    lease_token uuid,
    last_error varchar(64),
    quarantined boolean NOT NULL DEFAULT false,
    FOREIGN KEY (tenant_id, branch_id, order_id) REFERENCES orders (tenant_id, branch_id, order_id)
);
CREATE INDEX order_outbox_scope ON order_outbox (tenant_id, branch_id, next_attempt_at, event_id)
    WHERE acknowledged_at IS NULL AND NOT quarantined;

DO $$
DECLARE table_name text;
BEGIN
    FOREACH table_name IN ARRAY ARRAY['orders','order_table_epochs','order_items','order_send_batches',
                                    'order_send_parts','order_operations','order_outbox'] LOOP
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

-- A retry must not replace the identity of an already committed Recipe reference or amount.
CREATE FUNCTION order_immutable_send() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Committed Order send records are immutable' USING ERRCODE = '23514';
END $$;
CREATE TRIGGER order_batch_immutable BEFORE UPDATE OR DELETE ON order_send_batches
    FOR EACH ROW EXECUTE FUNCTION order_immutable_send();
CREATE TRIGGER order_part_immutable BEFORE UPDATE OR DELETE ON order_send_parts
    FOR EACH ROW EXECUTE FUNCTION order_immutable_send();

CREATE FUNCTION order_guard_item_financials() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE paid boolean;
BEGIN
    SELECT status IN ('PAID','PARTIALLY_REFUNDED','REFUNDED') INTO paid FROM orders
      WHERE tenant_id=OLD.tenant_id AND branch_id=OLD.branch_id AND order_id=OLD.order_id;
    IF TG_OP = 'DELETE' THEN
        IF OLD.status <> 'DRAFT' OR paid THEN
            RAISE EXCEPTION 'Committed item is immutable' USING ERRCODE = '23514';
        END IF;
        RETURN OLD;
    END IF;
    IF (OLD.status <> 'DRAFT' OR paid) AND
       ROW(NEW.tenant_id,NEW.branch_id,NEW.order_id,NEW.variant_id,NEW.quantity,NEW.unit_price_snapshot,
           NEW.vat_rate,NEW.quote,NEW.note,NEW.created_by,NEW.created_at)
       IS DISTINCT FROM
       ROW(OLD.tenant_id,OLD.branch_id,OLD.order_id,OLD.variant_id,OLD.quantity,OLD.unit_price_snapshot,
           OLD.vat_rate,OLD.quote,OLD.note,OLD.created_by,OLD.created_at) THEN
        RAISE EXCEPTION 'Committed financial data is immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER order_item_financial_guard BEFORE UPDATE OR DELETE ON order_items
    FOR EACH ROW EXECUTE FUNCTION order_guard_item_financials();

CREATE FUNCTION order_guard_paid_snapshot() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status IN ('PAID','PARTIALLY_REFUNDED','REFUNDED') AND
       ROW(NEW.shift_id,NEW.table_id,NEW.source,NEW.created_by,NEW.created_at,NEW.paid_snapshot)
       IS DISTINCT FROM ROW(OLD.shift_id,OLD.table_id,OLD.source,OLD.created_by,OLD.created_at,OLD.paid_snapshot) THEN
        RAISE EXCEPTION 'Paid financial snapshot is immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER order_paid_snapshot_guard BEFORE UPDATE ON orders
    FOR EACH ROW EXECUTE FUNCTION order_guard_paid_snapshot();

CREATE FUNCTION order_guard_new_paid_item() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM orders WHERE tenant_id=NEW.tenant_id AND branch_id=NEW.branch_id
               AND order_id=NEW.order_id AND status IN ('PAID','PARTIALLY_REFUNDED','REFUNDED')) THEN
        RAISE EXCEPTION 'Cannot add financial data after payment' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER order_new_paid_item_guard AFTER INSERT ON order_items
    FOR EACH ROW EXECUTE FUNCTION order_guard_new_paid_item();

CREATE FUNCTION order_guard_sent_quantity() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE line_quantity integer;
BEGIN
    SELECT quantity INTO line_quantity FROM order_items
      WHERE tenant_id=NEW.tenant_id AND branch_id=NEW.branch_id AND order_id=NEW.order_id
        AND order_item_id=NEW.order_item_id;
    IF line_quantity IS NULL OR NEW.quantity <> line_quantity THEN
        RAISE EXCEPTION 'Send must contain the complete unsent line quantity' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER order_sent_quantity_guard BEFORE INSERT ON order_send_parts
    FOR EACH ROW EXECUTE FUNCTION order_guard_sent_quantity();
