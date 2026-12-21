-- Match the split migration/runtime roles used by the Order database bootstrap.
-- Existing row security policies continue to enforce tenant and branch scope.
DO $$
BEGIN
    IF current_user = 'order_migrator'
        AND EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'order_runtime') THEN
        GRANT SELECT, INSERT, UPDATE
            ON public.reservation_windows, public.table_reservations
            TO order_runtime;

        GRANT SELECT, INSERT
            ON public.order_shift_seals,
               public.order_item_approvals,
               public.order_item_approval_uses,
               public.order_discount_approval_uses,
               public.order_refund_approval_uses
            TO order_runtime;
    END IF;
END
$$;
