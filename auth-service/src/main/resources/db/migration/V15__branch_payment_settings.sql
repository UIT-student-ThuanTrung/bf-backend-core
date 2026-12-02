ALTER TABLE branches ADD CONSTRAINT uk_branches_tenant_id_id UNIQUE (tenant_id, id);

CREATE TABLE branch_payment_settings (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    cash_enabled BOOLEAN NOT NULL,
    viet_qr_enabled BOOLEAN NOT NULL,
    card_enabled BOOLEAN NOT NULL,
    wallet_enabled BOOLEAN NOT NULL,
    vat_rate NUMERIC(5, 2) NOT NULL CHECK (vat_rate BETWEEN 0 AND 100),
    bank_bin VARCHAR(6),
    account_number VARCHAR(34),
    account_name VARCHAR(120),
    webhook_secret_ciphertext TEXT,
    viet_qr_verified_at TIMESTAMP WITH TIME ZONE,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uk_branch_payment_settings UNIQUE (tenant_id, branch_id),
    CONSTRAINT fk_payment_settings_branch FOREIGN KEY (tenant_id, branch_id)
        REFERENCES branches (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_payment_settings_account CHECK (
        (bank_bin IS NULL AND account_number IS NULL AND account_name IS NULL AND webhook_secret_ciphertext IS NULL)
        OR
        (bank_bin IS NOT NULL AND account_number IS NOT NULL AND account_name IS NOT NULL)
    ),
    CONSTRAINT ck_payment_settings_verification CHECK (
        (viet_qr_verified_at IS NULL OR webhook_secret_ciphertext IS NOT NULL)
        AND (NOT viet_qr_enabled OR viet_qr_verified_at IS NOT NULL)
    )
);

CREATE TABLE branch_payment_settings_audit (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    actor_id UUID NOT NULL,
    changed_fields TEXT NOT NULL,
    changed_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_branch_payment_settings_audit
    ON branch_payment_settings_audit (tenant_id, branch_id, changed_at);
