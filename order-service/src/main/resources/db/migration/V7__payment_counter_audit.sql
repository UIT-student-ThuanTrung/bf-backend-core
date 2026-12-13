ALTER TABLE order_payments
    ADD COLUMN original_counter UUID,
    ADD COLUMN collecting_counter UUID,
    ADD COLUMN substitute_reason VARCHAR(255),
    ADD CONSTRAINT payment_counter_audit CHECK (
      (original_counter IS NULL AND collecting_counter IS NULL AND substitute_reason IS NULL)
      OR (original_counter IS NOT NULL AND collecting_counter IS NOT NULL AND
          ((original_counter=collecting_counter AND substitute_reason IS NULL)
           OR (original_counter<>collecting_counter AND nullif(btrim(substitute_reason),'') IS NOT NULL))));
