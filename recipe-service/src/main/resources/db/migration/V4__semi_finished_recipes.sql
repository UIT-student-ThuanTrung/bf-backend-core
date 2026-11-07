ALTER TABLE recipes DROP CONSTRAINT recipes_owner_type_check;
ALTER TABLE recipes ADD CONSTRAINT recipes_owner_type_check CHECK(owner_type IN ('PRODUCT_VARIANT','OPTION_ITEM','INGREDIENT'));
ALTER TABLE recipes ADD COLUMN output_quantity NUMERIC(12,3);
ALTER TABLE recipes ADD COLUMN output_unit VARCHAR(30);
ALTER TABLE recipe_lines ADD COLUMN ingredient_kind VARCHAR(15) NOT NULL DEFAULT 'RAW' CHECK(ingredient_kind IN ('RAW','SEMI_FINISHED'));
ALTER TABLE recipes ADD CONSTRAINT production_output_check CHECK (
    (owner_type='INGREDIENT' AND output_quantity IS NOT NULL AND output_quantity>0 AND output_unit IS NOT NULL AND btrim(output_unit)<>'') OR
    (owner_type<>'INGREDIENT' AND output_quantity IS NULL AND output_unit IS NULL));
