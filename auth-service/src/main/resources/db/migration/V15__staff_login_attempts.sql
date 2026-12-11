CREATE TABLE staff_login_attempts (
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    username VARCHAR(100) NOT NULL,
    failures INTEGER NOT NULL DEFAULT 0 CHECK (failures BETWEEN 0 AND 5),
    locked_until TIMESTAMPTZ,
    PRIMARY KEY (tenant_id, username)
);

ALTER TABLE staff_login_attempts ENABLE ROW LEVEL SECURITY;
ALTER TABLE staff_login_attempts FORCE ROW LEVEL SECURITY;
CREATE POLICY staff_login_tenant ON staff_login_attempts
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);
