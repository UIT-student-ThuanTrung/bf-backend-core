-- Serialize every line mutation with confirmation, including inserts and reparenting.
CREATE OR REPLACE FUNCTION protect_purchase_line() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    previous_receipt UUID;
    next_receipt UUID;
    scoped_tenant UUID;
    parent RECORD;
BEGIN
    IF TG_OP <> 'INSERT' THEN previous_receipt := OLD.receipt_id; scoped_tenant := OLD.tenant_id; END IF;
    IF TG_OP <> 'DELETE' THEN next_receipt := NEW.receipt_id; scoped_tenant := NEW.tenant_id; END IF;
    FOR parent IN SELECT receipt_id,status FROM purchase_receipts
        WHERE tenant_id=scoped_tenant AND receipt_id IN (previous_receipt,next_receipt)
        ORDER BY receipt_id FOR UPDATE
    LOOP
        IF parent.status='CONFIRMED' THEN RAISE EXCEPTION 'Confirmed receipt line is immutable'; END IF;
    END LOOP;
    IF TG_OP='DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END; $$;
DROP TRIGGER immutable_confirmed_purchase_line ON purchase_receipt_lines;
CREATE TRIGGER immutable_confirmed_purchase_line BEFORE INSERT OR UPDATE OR DELETE ON purchase_receipt_lines
    FOR EACH ROW EXECUTE FUNCTION protect_purchase_line();
