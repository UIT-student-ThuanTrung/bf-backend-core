ALTER TABLE kitchen_tickets ALTER COLUMN table_name TYPE varchar(100);
ALTER TABLE kitchen_ticket_items ADD COLUMN serving_table_id uuid;
ALTER TABLE kitchen_ticket_items ADD COLUMN serving_table_name varchar(255);
ALTER TABLE kitchen_ticket_items ADD COLUMN table_revision bigint;
