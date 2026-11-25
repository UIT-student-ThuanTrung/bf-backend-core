package com.bf.catalog.controller;

import com.bf.catalog.repository.ProductBranchSettingRepository;
import com.bf.catalog.service.SalesQuoteSelectionService;
import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.BadRequestException;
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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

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

    public record OptionQuote(UUID optionItemId, BigDecimal priceDeltaSnapshot) {}

    public record SalesQuoteResponse(
            UUID variantId,
            BigDecimal unitPriceSnapshot,
            BigDecimal vatRate,
            UUID prepAreaId,
            String revision,
            Instant verifiedAt,
            List<OptionQuote> options
    ) {}

    private final SalesQuoteSelectionService selectionService;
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

        var selection = selectionService.select(tenantId, request.variantId(), request.optionItemIds());
        if (branchId != null) {
            productBranchSettingRepository
                    .findByTenantIdAndBranchIdAndProductId(tenantId, branchId, selection.productId())
                    .ifPresent(setting -> {
                        if (Boolean.FALSE.equals(setting.getIsAvailable())) {
                            throw new BadRequestException("Product is temporarily out of stock at this branch");
                        }
                    });
        }

        List<OptionQuote> optionQuotes = new ArrayList<>();
        for (var item : selection.options()) {
            BigDecimal delta = item.priceDelta() != null ? item.priceDelta().setScale(0, RoundingMode.HALF_UP) : BigDecimal.ZERO;
            optionQuotes.add(new OptionQuote(item.optionItemId(), delta));
        }

        BigDecimal unitPrice = selection.basePrice() != null ? selection.basePrice().setScale(0, RoundingMode.HALF_UP) : BigDecimal.ZERO;
        BigDecimal vatRate = selection.vatRate() != null ? selection.vatRate().stripTrailingZeros() : new BigDecimal("8");
        if (!Set.of("0", "5", "8", "10").contains(vatRate.toPlainString())) {
            vatRate = new BigDecimal("8");
        }

        UUID prepAreaId = selection.prepAreaId();
        if (prepAreaId == null) {
            prepAreaId = UUID.nameUUIDFromBytes(("default-prep-area-" + tenantId).getBytes(StandardCharsets.UTF_8));
        }

        String revision = "v" + (selection.productUpdatedAt() != null ? selection.productUpdatedAt().toEpochMilli() : 1L);
        Instant verifiedAt = Instant.now();

        SalesQuoteResponse response = new SalesQuoteResponse(
                selection.variantId(),
                unitPrice,
                vatRate,
                prepAreaId,
                revision,
                verifiedAt,
                optionQuotes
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
