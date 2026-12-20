CREATE TABLE kds_screens (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    display_name varchar(80) NOT NULL CHECK (btrim(display_name) <> ''),
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX kds_screen_name ON kds_screens(tenant_id, branch_id, lower(display_name));
ALTER TABLE kds_screens ENABLE ROW LEVEL SECURITY;
ALTER TABLE kds_screens FORCE ROW LEVEL SECURITY;
CREATE POLICY kitchen_tenant ON kds_screens
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);
