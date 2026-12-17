ALTER TABLE branch_printers ENABLE ROW LEVEL SECURITY;
ALTER TABLE branch_printers FORCE ROW LEVEL SECURITY;
CREATE POLICY kitchen_tenant ON branch_printers
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE kitchen_status_history ENABLE ROW LEVEL SECURITY;
ALTER TABLE kitchen_status_history FORCE ROW LEVEL SECURITY;
CREATE POLICY kitchen_tenant ON kitchen_status_history
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE kitchen_ticket_items ENABLE ROW LEVEL SECURITY;
ALTER TABLE kitchen_ticket_items FORCE ROW LEVEL SECURITY;
CREATE POLICY kitchen_tenant ON kitchen_ticket_items
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE kitchen_tickets ENABLE ROW LEVEL SECURITY;
ALTER TABLE kitchen_tickets FORCE ROW LEVEL SECURITY;
CREATE POLICY kitchen_tenant ON kitchen_tickets
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE prep_area_product_mappings ENABLE ROW LEVEL SECURITY;
ALTER TABLE prep_area_product_mappings FORCE ROW LEVEL SECURITY;
CREATE POLICY kitchen_tenant ON prep_area_product_mappings
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE prep_areas ENABLE ROW LEVEL SECURITY;
ALTER TABLE prep_areas FORCE ROW LEVEL SECURITY;
CREATE POLICY kitchen_tenant ON prep_areas
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE print_audit_logs ENABLE ROW LEVEL SECURITY;
ALTER TABLE print_audit_logs FORCE ROW LEVEL SECURITY;
CREATE POLICY kitchen_tenant ON print_audit_logs
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE print_jobs ENABLE ROW LEVEL SECURITY;
ALTER TABLE print_jobs FORCE ROW LEVEL SECURITY;
CREATE POLICY kitchen_tenant ON print_jobs
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE staff_prep_area_assignments ENABLE ROW LEVEL SECURITY;
ALTER TABLE staff_prep_area_assignments FORCE ROW LEVEL SECURITY;
CREATE POLICY kitchen_tenant ON staff_prep_area_assignments
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

-- Receipt evidence is scoped by its ticket, which is itself protected by RLS.
ALTER TABLE kitchen_inbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE kitchen_inbox FORCE ROW LEVEL SECURITY;
CREATE POLICY kitchen_receipt_tenant ON kitchen_inbox
    USING (EXISTS (SELECT 1 FROM kitchen_tickets t
                   WHERE t.id = kitchen_inbox.ticket_id AND t.event_id = kitchen_inbox.event_id
                     AND t.order_id = kitchen_inbox.order_id AND t.batch_id = kitchen_inbox.batch_id));
