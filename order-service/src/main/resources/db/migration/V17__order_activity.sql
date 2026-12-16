CREATE FUNCTION order_protect_activity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Order activity is immutable' USING ERRCODE = '23514';
END;
$$;

CREATE TRIGGER refund_history_immutable BEFORE UPDATE OR DELETE ON order_refunds
FOR EACH ROW EXECUTE FUNCTION order_protect_activity();
CREATE TRIGGER item_approval_immutable BEFORE UPDATE OR DELETE ON order_item_approvals
FOR EACH ROW EXECUTE FUNCTION order_protect_activity();
CREATE TRIGGER item_approval_use_immutable BEFORE UPDATE OR DELETE ON order_item_approval_uses
FOR EACH ROW EXECUTE FUNCTION order_protect_activity();
