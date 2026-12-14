CREATE TABLE reservation_windows (
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    before_minutes integer NOT NULL CHECK (before_minutes > 0),
    after_minutes integer NOT NULL CHECK (after_minutes > 0),
    changed_by uuid NOT NULL,
    PRIMARY KEY (tenant_id, branch_id)
);

CREATE TABLE table_reservations (
    tenant_id uuid NOT NULL,
    branch_id uuid NOT NULL,
    reservation_id uuid NOT NULL,
    table_id uuid NOT NULL,
    appointment timestamptz NOT NULL,
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL,
    guests integer NOT NULL CHECK (guests > 0),
    guest_name text,
    phone text,
    created_by uuid NOT NULL,
    state text NOT NULL CHECK (state IN ('HELD','CANCELLED','ARRIVED','EXPIRED')),
    PRIMARY KEY (tenant_id, branch_id, reservation_id),
    CHECK (starts_at < appointment AND appointment < ends_at),
    CHECK (CASE WHEN state = 'HELD' THEN guest_name IS NOT NULL AND phone IS NOT NULL
                ELSE guest_name IS NULL AND phone IS NULL END)
);
CREATE INDEX table_reservations_active ON table_reservations (tenant_id,branch_id,table_id,ends_at)
    WHERE state='HELD';

DO $$
DECLARE relation text;
BEGIN
    FOREACH relation IN ARRAY ARRAY['reservation_windows','table_reservations'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', relation);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', relation);
        EXECUTE format('CREATE POLICY order_scope ON %I USING (
            tenant_id = nullif(current_setting(''app.tenant_id'', true), '''')::uuid AND
            branch_id = nullif(current_setting(''app.branch_id'', true), '''')::uuid)
            WITH CHECK (
            tenant_id = nullif(current_setting(''app.tenant_id'', true), '''')::uuid AND
            branch_id = nullif(current_setting(''app.branch_id'', true), '''')::uuid)', relation);
    END LOOP;
END $$;
