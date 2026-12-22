package com.bf.catalog.service.impl;

import com.bf.catalog.service.SalesQuoteService;
import com.bf.catalog.service.SalesQuoteSelectionService;
import com.bf.catalog.dto.request.SalesQuoteRequest;
import com.bf.catalog.dto.response.OptionQuote;
import com.bf.catalog.dto.response.SalesQuoteResponse;
import com.bf.catalog.dto.request.QuoteV2Request;
import com.bf.catalog.dto.response.QuoteFacts;
import com.bf.catalog.exception.QuoteFailure;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Set;
import com.bf.catalog.entity.ProductBranchSetting;
import com.bf.catalog.repository.ProductBranchSettingRepository;
import com.bf.common.exception.BadRequestException;
import org.springframework.stereotype.Service;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.dialect.PostgreSQLDialect;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.List;
import java.util.UUID;

/** Prepares v2 quote facts; selection retains its own proxied read-only snapshot transaction. */
@Service
public class SalesQuotePreparationService implements SalesQuoteService {

    private final SalesQuoteSelectionService selections;

    private final ProductBranchSettingRepository branchSettings;

    private boolean postgres;

    @Autowired
    void configureDialect(EntityManagerFactory factory) {
        postgres = factory.unwrap(SessionFactoryImplementor.class).getJdbcServices().getDialect() instanceof PostgreSQLDialect;
    }

    public SalesQuotePreparationService(
            SalesQuoteSelectionService selections, ProductBranchSettingRepository branchSettings
    ) {
        this.selections = selections;
        this.branchSettings = branchSettings;
    }

    // Deliberately no outer transaction: availability is read after the selection snapshot completes.
    public SalesQuoteSelectionService.Selection prepare(
            UUID tenantId, UUID branchId, UUID variantId, List<UUID> optionItemIds
    ) {
        var selection = selectWithIdentity(tenantId, variantId, optionItemIds);
        branchMenu(tenantId, branchId, selection.productId());
        return selection;
    }

    private SalesQuoteSelectionService.Selection selectWithIdentity(
            UUID tenantId, UUID variantId, List<UUID> optionItemIds
    ) {
        var selection = selections.select(tenantId, variantId, optionItemIds);
        if (selection.categoryId() == null) {
            throw new IdentityUnavailableException();
        }
        return selection;
    }

    @Override
    public QuoteFacts quoteV2(QuoteV2Request request) {
        SalesQuoteSelectionService.Selection selection =
                selectWithIdentity(request.tenantId(), request.variantId(), request.optionItemIds());
        var setting = branchMenu(request.tenantId(), request.branchId(), selection.productId());
        SalesQuoteResponse quote = calculate(selection, setting, false);
        return new QuoteFacts(2, request.requestId(), request.tenantId(), request.branchId(), selection.productId(),
                selection.categoryId(), selection.variantId(), quote.unitPriceSnapshot(), quote.vatRate(),
                quote.revision(), quote.verifiedAt(), quote.options(), selection.productName(), selection.variantName());
    }

    @Override
    public SalesQuoteResponse quote(UUID tenantId, UUID branchId, SalesQuoteRequest request) {
        SalesQuoteSelectionService.Selection selection =
                selections.select(tenantId, request.variantId(), request.optionItemIds());
        var setting = branchMenu(tenantId, branchId, selection.productId());
        return calculate(selection, setting, true);
    }

    private ProductBranchSetting branchMenu(UUID tenantId, UUID branchId, UUID productId) {
        if (branchId == null) {
            return null;
        }

        ProductBranchSetting branchSetting = (postgres
                ? branchSettings.quoteSetting(tenantId, branchId, productId)
                : branchSettings.findByTenantIdAndBranchIdAndProductId(tenantId, branchId, productId))
                .orElse(null);
        if (branchSetting != null && !branchSetting.allowsSale()) {
            throw new BadRequestException("Product is temporarily out of stock at this branch");
        }
        return branchSetting;
    }

    private SalesQuoteResponse calculate(
            SalesQuoteSelectionService.Selection selection, ProductBranchSetting setting, boolean legacy
    ) {
        List<OptionQuote> optionQuotes = new ArrayList<>();
        for (var item : selection.options()) {
            BigDecimal delta = item.priceDelta() != null
                    ? item.priceDelta().setScale(0, RoundingMode.HALF_UP) : BigDecimal.ZERO;
            optionQuotes.add(new OptionQuote(item.optionItemId(), delta, item.name(), item.groupName()));
        }

        BigDecimal base = setting != null && setting.getMenuPrice() != null
                ? setting.getMenuPrice() : selection.basePrice();
        BigDecimal unitPrice = base != null ? base.setScale(0, RoundingMode.HALF_UP) : BigDecimal.ZERO;
        BigDecimal vatRate = selection.vatRate() != null ? selection.vatRate().stripTrailingZeros() : new BigDecimal("8");
        if (!Set.of("0", "5", "8", "10").contains(vatRate.toPlainString())) {
            vatRate = new BigDecimal("8");
        }

        UUID prepAreaId = selection.prepAreaId();
        if (legacy && prepAreaId == null) {
            throw new QuoteFailure(409, "ROUTING_NOT_CONFIGURED");
        }

        String revision = "v" + (selection.productUpdatedAt() != null ? selection.productUpdatedAt().toEpochMilli() : 1L);
        if (setting != null && setting.getMenuPrice() != null) {
            revision += "-b" + unitPrice.toPlainString();
        }
        Instant verifiedAt = Instant.now();

        return new SalesQuoteResponse(
                selection.variantId(),
                unitPrice,
                vatRate,
                prepAreaId,
                revision,
                verifiedAt,
                optionQuotes,
                selection.productId(),
                selection.categoryId(),
                null,
                null
        );
    }

    public static final class IdentityUnavailableException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public IdentityUnavailableException() {
            super("Catalog category identity is unavailable");
        }
    }
}
