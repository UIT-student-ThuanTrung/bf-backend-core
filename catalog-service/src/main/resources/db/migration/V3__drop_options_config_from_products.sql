-- Phase 1 (v5 DB Migration): Drop legacy options_config column from products
DROP INDEX IF EXISTS idx_products_options_config;
ALTER TABLE products DROP COLUMN IF EXISTS options_config;
