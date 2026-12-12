CREATE TABLE IF NOT EXISTS tenant_code_sequences (
    scope_id UUID NOT NULL,
    entity_type VARCHAR(32) NOT NULL,
    current_value BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (scope_id, entity_type)
);
