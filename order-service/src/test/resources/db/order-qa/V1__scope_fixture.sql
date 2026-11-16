-- TEST FIXTURE ONLY. No production Order business schema or API is defined here.
CREATE TABLE qa_records (
    id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL,
    operation_key UUID NOT NULL, value INTEGER NOT NULL,
    UNIQUE(tenant_id,branch_id,id), UNIQUE(tenant_id,branch_id,operation_key)
);
CREATE TABLE qa_children (
    id UUID PRIMARY KEY, tenant_id UUID NOT NULL, branch_id UUID NOT NULL, parent_id UUID NOT NULL,
    FOREIGN KEY(tenant_id,branch_id,parent_id) REFERENCES qa_records(tenant_id,branch_id,id)
);
CREATE INDEX qa_children_scope ON qa_children(tenant_id,branch_id,parent_id);
ALTER TABLE qa_records ENABLE ROW LEVEL SECURITY;
ALTER TABLE qa_records FORCE ROW LEVEL SECURITY;
ALTER TABLE qa_children ENABLE ROW LEVEL SECURITY;
ALTER TABLE qa_children FORCE ROW LEVEL SECURITY;
CREATE POLICY qa_records_scope ON qa_records USING (
    tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid
    AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid
) WITH CHECK (
    tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid
    AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid
);
CREATE POLICY qa_children_scope ON qa_children USING (
    tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid
    AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid
) WITH CHECK (
    tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid
    AND branch_id=nullif(current_setting('app.branch_id',true),'')::uuid
);
