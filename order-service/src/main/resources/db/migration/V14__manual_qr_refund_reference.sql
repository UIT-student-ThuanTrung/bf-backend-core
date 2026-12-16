ALTER TABLE order_refunds
    ADD COLUMN manual_qr_refund_reference varchar(128),
    ADD CONSTRAINT order_refunds_manual_qr_reference CHECK (
        manual_qr_refund_reference IS NULL
        OR (payment_method = 'VIETQR' AND char_length(manual_qr_refund_reference) > 0)
    );

CREATE UNIQUE INDEX order_refunds_manual_qr_reference_unique
    ON order_refunds (tenant_id, manual_qr_refund_reference)
    WHERE manual_qr_refund_reference IS NOT NULL;
