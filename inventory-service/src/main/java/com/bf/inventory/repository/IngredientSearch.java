package com.bf.inventory.repository;

/** Both pages and their totals use the same parameterized predicate under inventory RLS. */
final class IngredientSearch {
    private IngredientSearch() {}

    static final String TERM = " cross join (select btrim(?::text) as term) search ";
    static final String MATCH = """
            and (term='' or i.barcode=term or position(lower(term) in lower(i.ingredient_code))>0
                or position(%1$s in %2$s)>0
                or exists (
                    select 1 from purchase_receipt_lines l
                    join purchase_receipts r using(tenant_id,branch_id,receipt_id)
                    where l.tenant_id=i.tenant_id and l.ingredient_id=i.ingredient_id
                      and l.branch_id=nullif(current_setting('app.branch_id',true),'')::uuid
                      and r.status='CONFIRMED' and %3$s=%1$s))
            """.formatted(fold("term"), fold("i.name"), fold("btrim(l.raw_name)"));
    static final String ORDER = """
            order by (term<>'' and (coalesce(i.barcode=term,false) or lower(i.ingredient_code)=lower(term))) desc,
                i.name,i.ingredient_id limit ? offset ?
            """;

    private static String fold(String expression) {
        return "lower(translate(regexp_replace(normalize(" + expression
                + ",NFD),'[̀-ͯ]','','g'),'đĐ','dD'))";
    }
}
