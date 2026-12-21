package com.bf.inventory.service;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.api.InventoryModels.Ingredient;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.security.InventoryIdentity;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class IngredientLookupService {
    private final InventoryRepository repository;

    public IngredientLookupService(InventoryRepository repository) {
        this.repository = repository;
    }

    public record UsageIngredient(UUID ingredientId, String ingredientCode, String name, String baseUnit) {}

    @Transactional(readOnly = true)
    public List<UsageIngredient> usage(InventoryIdentity who, String q) {
        if (who == null || who.tenantId() == null || who.branchId() == null || who.userId() == null
                || who.role() == null || !Set.of("CASHIER", "WAITER", "MANAGER", "OWNER").contains(who.role())) {
            throw new InventoryException(403, "Branch POS identity required");
        }
        if (q == null || q.isBlank() || q.length() > 120) {
            throw new InventoryException(400, "Invalid search text");
        }
        repository.scope(who);
        String term = q.strip();
        return repository.jdbc().query("""
                select ingredient_id, ingredient_code, name, base_unit
                from ingredients
                where tenant_id=? and is_active
                  and (position(lower(?) in lower(ingredient_code))>0 or position(lower(?) in lower(name))>0)
                order by (lower(ingredient_code)=lower(?)) desc, name, ingredient_id limit 20
                """, (r, n) -> new UsageIngredient(r.getObject(1, UUID.class),
                r.getString(2), r.getString(3), r.getString(4)), who.tenantId(), term, term, term);
    }

    public void barcode(InventoryIdentity who, UUID id, String value) {
        if (who == null || !Set.of("OWNER", "MANAGER").contains(who.role())) {
            throw new InventoryException(403, "Manager permission required");
        }
        repository.scope(who);
        repository.get(who.tenantId(), id, true);
        repository.jdbc().update(
                "update ingredients set barcode=?,version=version+1 where tenant_id=? and ingredient_id=?",
                value.trim(), who.tenantId(), id);
    }

    @Transactional(readOnly = true)
    public List<Ingredient> lookup(InventoryIdentity who, String q) {
        if (who == null || !Set.of("OWNER", "MANAGER", "STOREKEEPER").contains(who.role())) {
            throw new InventoryException(403, "Ingredient lookup permission required");
        }
        if (q == null || q.isBlank() || q.length() > 120) {
            throw new InventoryException(400, "Search between 1 and 120 characters required");
        }
        repository.scope(who);
        var ids = repository.jdbc().query("""
                WITH recent AS (
                  SELECT l.ingredient_id FROM purchase_receipt_lines l
                  JOIN purchase_receipts r USING(tenant_id,branch_id,receipt_id)
                  WHERE l.tenant_id=? AND l.branch_id=? AND r.status='CONFIRMED'
                    AND lower(trim(l.raw_name))=lower(trim(?))
                  ORDER BY r.confirmed_at DESC, r.receipt_id, l.position LIMIT 1
                )
                SELECT i.ingredient_id FROM ingredients i LEFT JOIN recent USING(ingredient_id)
                WHERE i.tenant_id=? AND i.is_active AND (recent.ingredient_id IS NOT NULL
                    OR i.barcode=? OR i.ingredient_code=upper(?) OR position(lower(?) in lower(i.name))>0)
                ORDER BY (coalesce(i.barcode=?,false) OR i.ingredient_code=upper(?)) DESC,
                    (recent.ingredient_id IS NOT NULL) DESC, i.name, i.ingredient_id LIMIT 20
                """, (r, n) -> r.getObject(1, UUID.class), who.tenantId(), who.branchId(),
                q, who.tenantId(), q, q, q, q, q);
        return ids.stream().map(id -> repository.get(who.tenantId(), id, false)).toList();
    }
}
