CREATE TRIGGER order_conditional_cancellation_immutable
    BEFORE UPDATE OR DELETE ON order_outbox
    FOR EACH ROW
    WHEN (OLD.target = 'KITCHEN' AND OLD.payload->>'action' = 'CANCEL_REQUESTED')
    EXECUTE FUNCTION protect_order_cancellation_history();

-- The first authenticated ACK is part of completion. A later write must not hide it.
CREATE TRIGGER order_cancellation_ack_immutable
    BEFORE UPDATE ON order_outbox
    FOR EACH ROW
    WHEN (OLD.target = 'KITCHEN' AND OLD.payload->>'action' IN ('ITEM_CANCELLED', 'CANCEL_REQUESTED')
          AND OLD.acknowledged_at IS NOT NULL AND NEW.acknowledged_at IS DISTINCT FROM OLD.acknowledged_at)
    EXECUTE FUNCTION order_protect_activity();
