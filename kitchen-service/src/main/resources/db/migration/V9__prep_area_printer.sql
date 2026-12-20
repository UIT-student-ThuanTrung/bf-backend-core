ALTER TABLE prep_areas ADD COLUMN printer_id UUID REFERENCES branch_printers(id) ON DELETE SET NULL;
