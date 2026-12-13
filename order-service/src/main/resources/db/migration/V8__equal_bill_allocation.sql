-- Existing tenant/branch policies on orders and order_payments apply unchanged.
ALTER TABLE orders
    ADD COLUMN bill_count integer CHECK (bill_count >= 2),
    ADD COLUMN bills_confirmed_by uuid,
    ADD COLUMN bills_confirmed_at timestamptz,
    ADD CONSTRAINT complete_bill_assignment CHECK (
        num_nonnulls(bill_count, bills_confirmed_by, bills_confirmed_at) IN (0, 3));

ALTER TABLE order_payments ADD COLUMN bill_number integer CHECK (bill_number >= 1);
