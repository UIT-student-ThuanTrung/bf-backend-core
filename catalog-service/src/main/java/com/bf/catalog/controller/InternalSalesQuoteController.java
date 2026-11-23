package com.bf.catalog.controller;

import com.bf.catalog.entity.OptionItem;
import com.bf.catalog.entity.Product;
import com.bf.catalog.entity.ProductVariant;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.repository.OptionItemRepository;
import com.bf.catalog.repository.ProductBranchSettingRepository;
import com.bf.catalog.repository.ProductVariantRepository;
import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.exception.UnauthorizedException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/internal/catalog")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Internal Sales Quote", description = "Internal APIs for order-service to verify price, VAT and options quote")
public class InternalSalesQuoteController {

    public record SalesQuoteRequest(
            @NotNull UUID variantId,
            @Min(1) int quantity,
            @NotNull List<UUID> optionItemIds,
            String note
    ) {}

    public record OptionQuote(
            UUID optionItemId,
            BigDecimal priceDeltaSnapshot,
            String optionName,
            String optionGroupName
    ) {
        public OptionQuote(UUID optionItemId, BigDecimal priceDeltaSnapshot) {
            this(optionItemId, priceDeltaSnapshot, null, null);
        }
    }

    public record SalesQuoteResponse(
            UUID variantId,
            BigDecimal unitPriceSnapshot,
            BigDecimal vatRate,
            UUID prepAreaId,
            String revision,
            Instant verifiedAt,
            List<OptionQuote> options,
            UUID productId,
            UUID categoryId,
            String productName,
            String variantName
    ) {
        public SalesQuoteResponse(
                UUID variantId,
                BigDecimal unitPriceSnapshot,
                BigDecimal vatRate,
                UUID prepAreaId,
                String revision,
                Instant verifiedAt,
                List<OptionQuote> options) {
            this(variantId, unitPriceSnapshot, vatRate, prepAreaId, revision, verifiedAt, options, null, null, null, null);
        }
    }

    private final ProductVariantRepository variantRepository;
    private final OptionItemRepository optionItemRepository;
    private final ProductBranchSettingRepository productBranchSettingRepository;

    @Value("${catalog.order-secret:catalog-internal-secret}")
    private String orderSecret;

    @Operation(summary = "Get verified sales quote for order item (Internal)")
    @PostMapping(value = "/sales-quote", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<SalesQuoteResponse>> getSalesQuote(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody SalesQuoteRequest request) {

        validateSecret(internalSecret);
        if (tenantId == null) {
            throw new UnauthorizedException("Missing X-Tenant-Id header");
        }

        ProductVariant variant = variantRepository.findByIdAndTenantId(request.variantId(), tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Product variant not found: " + request.variantId()));

        if (!variant.isActive()) {
            throw new BadRequestException("Product variant is inactive: " + request.variantId());
        }

        Product product = variant.getProduct();
        if (product == null || product.getStatus() != ProductStatus.ACTIVE) {
            throw new BadRequestException("Product is inactive or unavailable");
        }
        if (branchId != null) {
            productBranchSettingRepository
                    .findByTenantIdAndBranchIdAndProductId(tenantId, branchId, product.getId())
                    .ifPresent(setting -> {
                        if (Boolean.FALSE.equals(setting.getIsAvailable())) {
                            throw new BadRequestException("Product is temporarily out of stock at this branch");
                        }
                    });
        }

        List<OptionQuote> optionQuotes = new ArrayList<>();
        if (request.optionItemIds() != null && !request.optionItemIds().isEmpty()) {
            List<OptionItem> items = optionItemRepository.findByIdInAndTenantId(request.optionItemIds(), tenantId);
            if (items.size() != request.optionItemIds().size()) {
                throw new BadRequestException("One or more option items not found or invalid");
            }
            for (OptionItem item : items) {
                if (!item.isActive()) {
                    throw new BadRequestException("Option item is inactive: " + item.getId());
                }
                BigDecimal delta = item.getPriceDelta() != null ? item.getPriceDelta().setScale(0, RoundingMode.HALF_UP) : BigDecimal.ZERO;
                String groupName = item.getOptionGroup() != null ? item.getOptionGroup().getGroupName() : null;
                optionQuotes.add(new OptionQuote(item.getId(), delta, item.getItemName(), groupName));
            }
        }

        BigDecimal unitPrice = variant.getBasePrice() != null ? variant.getBasePrice().setScale(0, RoundingMode.HALF_UP) : BigDecimal.ZERO;
        BigDecimal vatRate = product.getVatRate() != null ? product.getVatRate().stripTrailingZeros() : new BigDecimal("8");
        if (!Set.of("0", "5", "8", "10").contains(vatRate.toPlainString())) {
            vatRate = new BigDecimal("8");
        }

        // Note: prepAreaId on products is legacy (P0). Prep area routing is owned exclusively by
        // kitchen-service US-39 branch mappings (/internal/v1/kitchen/route-items).
        // Kept here only as a fallback for unmigrated clients.
        UUID prepAreaId = product.getPrepAreaId();
        if (prepAreaId == null) {
            prepAreaId = UUID.nameUUIDFromBytes(("default-prep-area-" + tenantId).getBytes(StandardCharsets.UTF_8));
        }

        String revision = "v" + (product.getUpdatedAt() != null ? product.getUpdatedAt().toEpochMilli() : 1L);
        Instant verifiedAt = Instant.now();
        UUID categoryId = product.getCategory() != null ? product.getCategory().getId() : null;

        SalesQuoteResponse response = new SalesQuoteResponse(
                variant.getId(),
                unitPrice,
                vatRate,
                prepAreaId,
                revision,
                verifiedAt,
                optionQuotes,
                product.getId(),
                categoryId,
                product.getProductName(),
                variant.getSizeName()
        );

        return ResponseEntity.ok(ApiResponse.success(response));
    }

    private void validateSecret(String supplied) {
        if (orderSecret != null && !orderSecret.isBlank()) {
            if (supplied == null || !MessageDigest.isEqual(orderSecret.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8))) {
                throw new UnauthorizedException("Invalid internal secret");
            }
        }
    }
}
