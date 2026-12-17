-- PostgreSQL resolves these references at definition time. No privilege elevation.
CREATE FUNCTION catalog_owner_graph_valid(variant uuid)
RETURNS boolean LANGUAGE sql STABLE SECURITY INVOKER
BEGIN ATOMIC
    SELECT EXISTS (
        SELECT 1 FROM product_variants v
        JOIN products p ON p.id = v.product_id AND p.tenant_id = v.tenant_id
        WHERE v.id = variant
          AND v.tenant_id = nullif(current_setting('bf.evidence_tenant', true), '')::uuid
          AND NOT EXISTS (
              SELECT 1 FROM product_option_groups l
              LEFT JOIN option_groups g ON g.id = l.option_group_id
              WHERE l.product_id = p.id
                AND (l.tenant_id IS DISTINCT FROM v.tenant_id
                     OR g.tenant_id IS DISTINCT FROM v.tenant_id
                     OR EXISTS (SELECT 1 FROM option_items i
                                WHERE i.option_group_id = g.id
                                  AND i.tenant_id IS DISTINCT FROM v.tenant_id))
          )
    );
END;
