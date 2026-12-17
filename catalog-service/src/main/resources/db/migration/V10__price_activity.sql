CREATE TABLE price_activity (
    event_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    actor_id UUID NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    product_id UUID NOT NULL,
    variant_id UUID,
    action VARCHAR(20) NOT NULL CHECK (action IN ('PRODUCT_PRICE','VARIANT_PRICE','BRANCH_PRICE')),
    old_price NUMERIC, new_price NUMERIC,
    CHECK (old_price IS DISTINCT FROM new_price)
);
CREATE INDEX price_activity_scope_idx ON price_activity (tenant_id, branch_id, occurred_at);
ALTER TABLE price_activity ENABLE ROW LEVEL SECURITY;
ALTER TABLE price_activity FORCE ROW LEVEL SECURITY;
CREATE POLICY price_activity_scope ON price_activity
    USING (tenant_id=nullif(current_setting('bf.price_tenant',true),'')::uuid
       AND branch_id=nullif(current_setting('bf.price_branch',true),'')::uuid)
    WITH CHECK (tenant_id=nullif(current_setting('bf.price_tenant',true),'')::uuid
       AND branch_id=nullif(current_setting('bf.price_branch',true),'')::uuid
       AND actor_id=nullif(current_setting('bf.price_actor',true),'')::uuid);
CREATE FUNCTION immutable_price_history() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Price history is immutable';
END $$;
CREATE TRIGGER price_history_immutable BEFORE UPDATE OR DELETE ON price_activity
    FOR EACH ROW EXECUTE FUNCTION immutable_price_history();

-- Use the values of the locked row, including ON CONFLICT updates.
CREATE FUNCTION record_price_change() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    branch UUID := nullif(current_setting('bf.price_branch',true),'')::uuid;
    actor UUID := nullif(current_setting('bf.price_actor',true),'')::uuid;
    product UUID;
    variant UUID;
    previous NUMERIC;
    updated NUMERIC;
BEGIN
    IF TG_TABLE_NAME='products' THEN
        product := NEW.id;
        previous := OLD.price;
        updated := NEW.price;
    ELSIF TG_TABLE_NAME='product_variants' THEN
        product := NEW.product_id;
        variant := NEW.id;
        previous := OLD.base_price;
        updated := NEW.base_price;
    ELSE
        product := NEW.product_id;
        IF TG_OP='UPDATE' THEN previous := OLD.menu_price; END IF;
        updated := NEW.menu_price;
        IF previous IS DISTINCT FROM updated AND NEW.branch_id IS DISTINCT FROM branch THEN
            RAISE EXCEPTION 'Invalid price branch';
        END IF;
    END IF;
    IF previous IS DISTINCT FROM updated THEN
        IF NEW.tenant_id IS DISTINCT FROM nullif(current_setting('bf.price_tenant',true),'')::uuid THEN
            RAISE EXCEPTION 'Invalid price tenant';
        END IF;
        INSERT INTO price_activity (tenant_id,branch_id,actor_id,product_id,variant_id,action,old_price,new_price)
            VALUES (NEW.tenant_id,branch,actor,product,variant,TG_ARGV[0],previous,updated);
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER product_price_event AFTER UPDATE OF price ON products
    FOR EACH ROW EXECUTE FUNCTION record_price_change('PRODUCT_PRICE');
CREATE TRIGGER variant_price_event AFTER UPDATE OF base_price ON product_variants
    FOR EACH ROW EXECUTE FUNCTION record_price_change('VARIANT_PRICE');
CREATE TRIGGER branch_price_event AFTER INSERT OR UPDATE OF menu_price ON product_branch_settings
    FOR EACH ROW EXECUTE FUNCTION record_price_change('BRANCH_PRICE');
