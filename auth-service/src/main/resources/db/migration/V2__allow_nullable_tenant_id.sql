-- Step 1 (KiotViet model): Allow tenant_id and password_hash to be nullable for initial owner registration
ALTER TABLE users ALTER COLUMN tenant_id DROP NOT NULL;
ALTER TABLE users ALTER COLUMN password_hash DROP NOT NULL;

-- Ensure email and phone can be uniquely identified for owner accounts
CREATE UNIQUE INDEX IF NOT EXISTS uk_users_email_not_null ON users (email) WHERE email IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uk_users_phone_not_null ON users (phone) WHERE phone IS NOT NULL;
