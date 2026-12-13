-- Migration V4: Add visual floor-plan fields (shape, rotation) to tables

ALTER TABLE tables
    ADD COLUMN IF NOT EXISTS shape VARCHAR(20) NOT NULL DEFAULT 'SQUARE'
        CHECK (shape IN ('SQUARE', 'RECTANGLE', 'ROUND'));

ALTER TABLE tables
    ADD COLUMN IF NOT EXISTS rotation INT NOT NULL DEFAULT 0;
