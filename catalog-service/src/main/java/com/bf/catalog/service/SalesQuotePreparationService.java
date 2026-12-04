package com.bf.catalog.service;

import com.bf.catalog.repository.ProductBranchSettingRepository;
import com.bf.common.exception.BadRequestException;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Prepares v2 quote facts; selection retains its own proxied read-only snapshot transaction. */
@Service
public class SalesQuotePreparationService {
    private final SalesQuoteSelectionService selections;
    private final ProductBranchSettingRepository branchSettings;

    public SalesQuotePreparationService(SalesQuoteSelectionService selections,
                                       ProductBranchSettingRepository branchSettings) {
        this.selections = selections;
        this.branchSettings = branchSettings;
    }

    // Deliberately no outer transaction: availability is read after the selection snapshot completes.
    public SalesQuoteSelectionService.Selection prepare(UUID tenantId, UUID branchId, UUID variantId,
                                                       List<UUID> optionItemIds) {
        var selection = selections.select(tenantId, variantId, optionItemIds);
        if (selection.categoryId() == null) {
            throw new IdentityUnavailableException();
        }
        if (branchId != null) {
            branchSettings.findByTenantIdAndBranchIdAndProductId(tenantId, branchId, selection.productId())
                    .ifPresent(setting -> {
                        if (Boolean.FALSE.equals(setting.getIsAvailable())) {
                            throw new BadRequestException("Product is temporarily out of stock at this branch");
                        }
                    });
        }
        return selection;
    }

    public static final class IdentityUnavailableException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public IdentityUnavailableException() {
            super("Catalog category identity is unavailable");
        }
    }
}
