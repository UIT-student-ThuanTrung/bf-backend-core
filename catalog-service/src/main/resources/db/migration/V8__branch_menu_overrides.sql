ALTER TABLE product_branch_settings
    ADD COLUMN menu_available BOOLEAN,
    ADD COLUMN menu_price NUMERIC(12,0) CHECK (menu_price >= 0);
