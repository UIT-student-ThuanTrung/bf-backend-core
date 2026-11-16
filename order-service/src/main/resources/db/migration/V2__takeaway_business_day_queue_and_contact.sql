ALTER TABLE orders ADD COLUMN order_type varchar(20) NOT NULL DEFAULT 'DINE_IN';
ALTER TABLE orders ADD COLUMN queue_no varchar(10);
ALTER TABLE orders ADD COLUMN business_date date;
ALTER TABLE orders ADD COLUMN queue_context jsonb;
ALTER TABLE orders ADD COLUMN completed_at timestamptz;
ALTER TABLE orders ALTER COLUMN table_id DROP NOT NULL;
ALTER TABLE orders DROP CONSTRAINT orders_claim_epoch_check;
ALTER TABLE orders ADD CONSTRAINT orders_type_and_table CHECK (
    (order_type='DINE_IN' AND table_id IS NOT NULL AND claim_epoch>0
        AND queue_no IS NULL AND business_date IS NULL AND queue_context IS NULL)
    OR (order_type='TAKEAWAY' AND table_id IS NULL AND NOT holds_table AND claim_epoch=0
        AND source='POS' AND queue_no IS NOT NULL AND queue_no ~ '^[0-9]{3,10}$' AND queue_no::bigint>0
        AND business_date IS NOT NULL AND queue_context IS NOT NULL)
);
CREATE UNIQUE INDEX orders_takeaway_queue ON orders(tenant_id,branch_id,business_date,(queue_no::bigint))
    WHERE order_type='TAKEAWAY';

CREATE TABLE order_queue_counters (
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    business_date date NOT NULL,
    start_value bigint NOT NULL CHECK(start_value>=1),
    limit_value bigint NOT NULL CHECK(limit_value>=start_value AND limit_value<=9999999999),
    last_value bigint NOT NULL CHECK(last_value>=start_value AND last_value<=limit_value),
    PRIMARY KEY(tenant_id,branch_id,business_date)
);

-- Contact never enters Order replay responses, outbox or Kitchen snapshots.
CREATE TABLE order_contacts (
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    order_id uuid NOT NULL,
    name varchar(120),
    phone varchar(15),
    contact_retention_days integer NOT NULL CHECK(contact_retention_days BETWEEN 1 AND 7),
    contact_expires_at timestamptz,
    policy_revision varchar(200) NOT NULL,
    updated_at timestamptz NOT NULL,
    PRIMARY KEY(tenant_id,branch_id,order_id),
    FOREIGN KEY(tenant_id,branch_id,order_id) REFERENCES orders(tenant_id,branch_id,order_id),
    CHECK(name IS NOT NULL OR phone IS NOT NULL)
);
CREATE INDEX order_contacts_expiry ON order_contacts(tenant_id,branch_id,contact_expires_at)
    WHERE contact_expires_at IS NOT NULL;
CREATE TABLE order_contact_audit (
    audit_id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    order_id uuid NOT NULL,
    action varchar(16) NOT NULL CHECK(action IN ('UPDATE','DELETE','EXPIRE')),
    actor_id uuid NOT NULL,
    actor_role varchar(24) NOT NULL,
    occurred_at timestamptz NOT NULL,
    FOREIGN KEY(tenant_id,branch_id,order_id) REFERENCES orders(tenant_id,branch_id,order_id)
);
CREATE INDEX order_contact_audit_scope ON order_contact_audit(tenant_id,branch_id,order_id,occurred_at);

DO $$
DECLARE name text;
BEGIN
    FOREACH name IN ARRAY ARRAY['order_queue_counters','order_contacts','order_contact_audit'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',name);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',name);
        EXECUTE format('CREATE POLICY order_scope ON %I USING (
            tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid AND
            branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid)
            WITH CHECK (
            tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid AND
            branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid)',name);
    END LOOP;
END $$;

CREATE FUNCTION order_guard_queue_identity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF ROW(NEW.order_type,NEW.queue_no,NEW.business_date,NEW.queue_context,NEW.table_id)
       IS DISTINCT FROM ROW(OLD.order_type,OLD.queue_no,OLD.business_date,OLD.queue_context,OLD.table_id)
       OR OLD.completed_at IS NOT NULL AND NEW.completed_at IS DISTINCT FROM OLD.completed_at THEN
        RAISE EXCEPTION 'Order queue identity/completion is immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER order_queue_identity_guard BEFORE UPDATE ON orders
    FOR EACH ROW EXECUTE FUNCTION order_guard_queue_identity();

CREATE FUNCTION order_guard_contact_lifecycle() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE completion timestamptz; kind varchar(20);
BEGIN
    EXECUTE format('SELECT completed_at,order_type FROM %I.orders WHERE tenant_id=$1 AND branch_id=$2 AND order_id=$3',TG_TABLE_SCHEMA)
      INTO completion,kind USING NEW.tenant_id,NEW.branch_id,NEW.order_id;
    IF kind IS DISTINCT FROM 'TAKEAWAY' THEN
        RAISE EXCEPTION 'Contact requires a scoped takeaway order' USING ERRCODE='23514';
    END IF;
    IF completion IS NOT NULL THEN
        IF TG_OP='INSERT' THEN
            RAISE EXCEPTION 'Cannot collect contact after completion' USING ERRCODE='23514';
        END IF;
        IF ROW(NEW.name,NEW.phone,NEW.contact_retention_days,NEW.policy_revision)
           IS DISTINCT FROM ROW(OLD.name,OLD.phone,OLD.contact_retention_days,OLD.policy_revision)
           OR NEW.contact_expires_at IS DISTINCT FROM completion+(NEW.contact_retention_days*interval '24 hours') THEN
            RAISE EXCEPTION 'Completed contact data and expiry are fixed' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER order_contact_lifecycle_guard BEFORE INSERT OR UPDATE ON order_contacts
    FOR EACH ROW EXECUTE FUNCTION order_guard_contact_lifecycle();
