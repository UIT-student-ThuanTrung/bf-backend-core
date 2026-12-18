CREATE TABLE branch_bank_hub_connections (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    company_xid UUID NOT NULL UNIQUE,
    account_xid UUID,
    sandbox BOOLEAN NOT NULL,
    CONSTRAINT uk_branch_bank_hub UNIQUE (tenant_id, branch_id, sandbox),
    CONSTRAINT fk_bank_hub_branch FOREIGN KEY (tenant_id, branch_id)
        REFERENCES branches (tenant_id, id) ON DELETE CASCADE
);

ALTER TABLE branch_bank_hub_connections ENABLE ROW LEVEL SECURITY;
ALTER TABLE branch_bank_hub_connections FORCE ROW LEVEL SECURITY;

CREATE POLICY bank_hub_branch_scope ON branch_bank_hub_connections
    USING (tenant_id = NULLIF(current_setting('bf.bank_hub_tenant', true), '')::uuid
        AND branch_id = NULLIF(current_setting('bf.bank_hub_branch', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('bf.bank_hub_tenant', true), '')::uuid
        AND branch_id = NULLIF(current_setting('bf.bank_hub_branch', true), '')::uuid);
