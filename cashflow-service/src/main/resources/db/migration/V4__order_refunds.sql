ALTER TABLE cashbook_entries DROP CONSTRAINT IF EXISTS cashbook_entries_source_type_check;
ALTER TABLE cashbook_entries ADD CONSTRAINT cashbook_entries_source_type_check
    CHECK (source_type IN ('RECEIPT_PAYMENT', 'ORDER_PAYMENT', 'ORDER_REFUND'));
