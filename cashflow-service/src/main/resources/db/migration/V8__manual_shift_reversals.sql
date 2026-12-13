ALTER TABLE cashbook_entries
    DROP CONSTRAINT cashbook_entries_source_type_check,
    ADD COLUMN original_entry_id BIGINT REFERENCES cashbook_entries(entry_id),
    ADD CONSTRAINT cashbook_entries_source_type_check CHECK (
      source_type IN ('RECEIPT_PAYMENT','ORDER_PAYMENT','ORDER_REFUND','MANUAL','MANUAL_REVERSAL')),
    ADD CONSTRAINT manual_reversal_link CHECK (
        (source_type<>'MANUAL_REVERSAL' AND original_entry_id IS NULL)
        OR (source_type='MANUAL_REVERSAL' AND original_entry_id IS NOT NULL
            AND created_by IS NOT NULL AND nullif(btrim(note),'') IS NOT NULL
            AND (fund<>'CASH' OR shift_id IS NOT NULL)));
CREATE UNIQUE INDEX one_reversal_per_original ON cashbook_entries(tenant_id,branch_id,original_entry_id)
    WHERE original_entry_id IS NOT NULL;
