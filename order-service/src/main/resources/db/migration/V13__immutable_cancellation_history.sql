CREATE FUNCTION protect_order_cancellation_history() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'Order cancellation history is immutable' USING ERRCODE = '23514';
    END IF;
    IF ROW(OLD.event_id, OLD.tenant_id, OLD.branch_id, OLD.order_id, OLD.operation_id,
           OLD.target, OLD.payload, OLD.actor_id, OLD.actor_role, OLD.created_at)
        IS DISTINCT FROM
        ROW(NEW.event_id, NEW.tenant_id, NEW.branch_id, NEW.order_id, NEW.operation_id,
           NEW.target, NEW.payload, NEW.actor_id, NEW.actor_role, NEW.created_at) THEN
        RAISE EXCEPTION 'Order cancellation history is immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER order_cancellation_history_immutable
    BEFORE UPDATE OR DELETE ON order_outbox
    FOR EACH ROW
    WHEN (OLD.target = 'KITCHEN' AND OLD.payload->>'action' = 'ITEM_CANCELLED')
    EXECUTE FUNCTION protect_order_cancellation_history();
