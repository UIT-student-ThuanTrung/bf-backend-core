-- No backfill of old audit facts. Only quantities and finite workflow states.
ALTER TABLE inventory_stocktake_audit
    ADD COLUMN before_value varchar(32),
    ADD COLUMN after_value varchar(32),
    ADD CONSTRAINT stocktake_before_value_safe CHECK (before_value IS NULL OR
        before_value IN ('OPEN','SUBMITTED','UNCOUNTED') OR before_value ~ '^[0-9]+([.][0-9]+)?$'),
    ADD CONSTRAINT stocktake_after_value_safe CHECK (after_value IS NULL OR
        after_value IN ('OPEN','SUBMITTED','APPROVED','CANCELLED','UNCOUNTED') OR after_value ~ '^[0-9]+([.][0-9]+)?$');
CREATE INDEX stocktake_owner_history ON inventory_stocktake_audit(tenant_id,branch_id,created_at DESC);

-- Capture only numeric counts and workflow states in the same transaction as the
-- immutable audit insert. A fresh round has different detail IDs.
CREATE FUNCTION capture_count_delta() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM set_config('app.stocktake_count_delta',
        json_build_object('id', NEW.detail_id, 'before', coalesce(OLD.counted_qty::text,'UNCOUNTED'),
                          'after', coalesce(NEW.counted_qty::text,'UNCOUNTED'))::text, true);
    RETURN NEW;
END $$;
CREATE TRIGGER capture_stocktake_count AFTER UPDATE OF counted_qty ON inventory_stocktake_details
    FOR EACH ROW EXECUTE FUNCTION capture_count_delta();

CREATE FUNCTION capture_stocktake_activity() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE delta json;
BEGIN
    IF NEW.action='COUNT' THEN
        delta := nullif(current_setting('app.stocktake_count_delta',true),'')::json;
        IF delta->>'id'=NEW.detail_id::text THEN
            NEW.before_value := delta->>'before';
            NEW.after_value := delta->>'after';
        END IF;
        PERFORM set_config('app.stocktake_count_delta','',true);
    ELSIF NEW.action='CREATE' THEN
        NEW.after_value := 'OPEN';
    ELSIF NEW.action='SUBMIT' THEN
        NEW.before_value := 'OPEN'; NEW.after_value := 'SUBMITTED';
    ELSIF NEW.action='REJECT' THEN
        NEW.before_value := 'SUBMITTED'; NEW.after_value := 'OPEN';
    ELSIF NEW.action='APPROVE' THEN
        NEW.before_value := 'SUBMITTED'; NEW.after_value := 'APPROVED';
    ELSIF NEW.action='RECOUNT' THEN
        NEW.after_value := 'OPEN';
    ELSIF NEW.action='CANCEL' THEN
        NEW.after_value := 'CANCELLED';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER project_stocktake_activity BEFORE INSERT ON inventory_stocktake_audit
    FOR EACH ROW EXECUTE FUNCTION capture_stocktake_activity();
