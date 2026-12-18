ALTER TABLE branch_payment_settings
    ADD COLUMN viet_qr_verification_amount BIGINT CHECK (viet_qr_verification_amount > 0);
