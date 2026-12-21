ALTER TABLE prep_areas ADD COLUMN service_mode varchar(12) NOT NULL DEFAULT 'KDS'
    CHECK (service_mode IN ('KDS','PRINTER','MANUAL'));
ALTER TABLE kitchen_tickets ADD COLUMN service_mode varchar(12) NOT NULL DEFAULT 'KDS'
    CHECK (service_mode IN ('KDS','PRINTER','MANUAL'));
