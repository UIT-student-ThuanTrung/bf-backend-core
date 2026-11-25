package com.bf.catalog.service;

import com.bf.common.multitenancy.TenantContextHolder;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Eligibility and the detached owner graph must describe the same Catalog read snapshot. */
@Service
@RequiredArgsConstructor
public class RecipeReferenceOwnerQueryService {
    private final SalesQuoteSelectionService selections;
    private final RecipeOwnerQueryService owners;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RecipeOwnerQueryService.Owner get(UUID variantId, List<UUID> selectedOptions) {
        var selected = selections.select(TenantContextHolder.requireTenantId(), variantId, selectedOptions);
        var owner = owners.get(RecipeOwnerQueryService.OwnerType.PRODUCT_VARIANT, variantId);
        if (!owner.active() || !selected.productId().equals(owner.productId())) {
            throw new SalesQuoteSelectionService.InvalidMetadataException();
        }
        return owner;
    }
}
