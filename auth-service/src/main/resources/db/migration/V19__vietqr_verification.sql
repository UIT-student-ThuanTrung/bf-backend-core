ALTER TABLE branch_payment_settings ADD COLUMN viet_qr_verification_reference varchar(13);
ALTER TABLE branch_payment_settings ADD COLUMN viet_qr_verification_started_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE branch_payment_settings ADD COLUMN viet_qr_verification_account varchar(34);
ALTER TABLE branch_payment_settings ADD COLUMN viet_qr_verification_actor uuid;
ALTER TABLE branch_payment_settings ADD COLUMN viet_qr_verification_transaction varchar(128);
