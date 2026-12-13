-- Legacy rows are preserved without inferring a device or an opening policy.
ALTER TABLE cash_shifts
    DROP CONSTRAINT cash_shifts_status_check,
    ADD COLUMN close_record JSONB,
    ADD COLUMN approved_by UUID,
    ADD COLUMN approved_at TIMESTAMPTZ,
    ADD COLUMN approval_reason VARCHAR(1000),
    ADD CONSTRAINT distinct_approver CHECK (
       (approved_by IS NULL AND approved_at IS NULL AND approval_reason IS NULL)
       OR (approved_by IS NOT NULL AND closed_by IS NOT NULL AND approved_by <> closed_by
           AND approved_at IS NOT NULL AND nullif(btrim(approval_reason),'') IS NOT NULL)),
    ADD COLUMN device_id UUID,
    ADD COLUMN counter_label VARCHAR(80),
    ADD COLUMN policy_revision UUID,
    ADD COLUMN opening_note VARCHAR(1000),
    ADD COLUMN suggested_cash NUMERIC(14,0),
    ADD CONSTRAINT shift_state CHECK (status IN ('OPENING','PREPARED','OPEN','VARIANCE_REVIEW','CLOSED','LOCKED')),
    ADD CONSTRAINT shift_revision FOREIGN KEY (tenant_id,branch_id,policy_revision)
      REFERENCES shift_policy_revisions(tenant_id,branch_id,revision),
    ADD CONSTRAINT counter_identity CHECK (
      (device_id IS NULL AND counter_label IS NULL AND policy_revision IS NULL AND status IN ('OPEN','CLOSED'))
      OR (device_id IS NOT NULL AND counter_label IS NOT NULL AND policy_revision IS NOT NULL)),
    ADD CONSTRAINT opening_explanation CHECK (suggested_cash IS NULL OR initial_balance=suggested_cash
      OR nullif(btrim(opening_note),'') IS NOT NULL);
DROP INDEX uk_open_shift_per_branch;
CREATE UNIQUE INDEX uk_open_shift_per_branch ON cash_shifts(tenant_id,branch_id)
    WHERE device_id IS NULL AND status='OPEN';
CREATE UNIQUE INDEX one_active_shift_per_pos ON cash_shifts(tenant_id,branch_id,device_id)
    WHERE device_id IS NOT NULL AND status <> 'LOCKED';
CREATE INDEX previous_shift_at_pos ON cash_shifts(tenant_id,branch_id,device_id,closed_at DESC)
    WHERE status='LOCKED';
