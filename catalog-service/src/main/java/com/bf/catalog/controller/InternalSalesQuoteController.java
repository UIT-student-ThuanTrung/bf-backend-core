package com.bf.catalog.controller;

import com.bf.catalog.repository.ProductBranchSettingRepository;
import com.bf.catalog.service.SalesQuoteSelectionService;
import com.bf.catalog.service.SalesQuotePreparationService;
import com.bf.catalog.service.SalesQuotePreparationService.IdentityUnavailableException;
import com.bf.catalog.config.OrderRoutingSecurityConfig;
import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.UnauthorizedException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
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
import org.springframework.web.bind.annotation.ExceptionHandler;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.Map;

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

    private final SalesQuoteSelectionService selectionService;
    private final ProductBranchSettingRepository productBranchSettingRepository;
    private final SalesQuotePreparationService preparationService;

    @Value("${catalog.order-secret:catalog-internal-secret}")
    private String orderSecret;

    public record QuoteV2Request(@Min(2) int schemaVersion, @NotNull UUID requestId,
            @NotNull UUID tenantId, @NotNull UUID branchId, @NotNull UUID variantId,
            @Min(1) int quantity, @NotNull List<@NotNull UUID> optionItemIds, String note) {}

    public record QuoteFacts(int schemaVersion, UUID requestId, UUID tenantId, UUID branchId,
            UUID productId, UUID categoryId, UUID variantId, BigDecimal unitPriceSnapshot,
            BigDecimal vatRate, String revision, Instant verifiedAt, List<OptionQuote> options) {}

    @PostMapping(value = "/v2/sales-quote", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Catalog-authoritative quote facts for Order", security = @SecurityRequirement(name = "orderRoutingService"))
    @Parameter(name = "X-Tenant-Id", in = ParameterIn.HEADER, required = true,
            description = "Canonical UUID in the provisioned grant; must match body scope.")
    @Parameter(name = "X-Branch-Id", in = ParameterIn.HEADER, required = true,
            description = "Canonical UUID in the provisioned tenant/branch grant.")
    public ResponseEntity<ApiResponse<QuoteFacts>> quoteV2(@Valid @RequestBody QuoteV2Request request) {
        var principal = OrderRoutingSecurityConfig.require("CATALOG_SALES_QUOTE");
        if (request.schemaVersion() != 2 || !principal.tenantId().equals(request.tenantId())
                || !principal.branchId().equals(request.branchId())) {
            throw new QuoteFailure(403, "SERVICE_SCOPE_FORBIDDEN");
        }
        var selection = preparationService.prepare(principal.tenantId(), principal.branchId(),
                request.variantId(), request.optionItemIds());
        var quote = calculate(selection, principal.tenantId(), principal.branchId(), false);
        return ResponseEntity.ok(ApiResponse.success(new QuoteFacts(2, request.requestId(), request.tenantId(), request.branchId(),
                selection.productId(), selection.categoryId(), selection.variantId(), quote.unitPriceSnapshot(),
                quote.vatRate(), quote.revision(), quote.verifiedAt(), quote.options())));
    }

    public static final class QuoteFailure extends RuntimeException {
        final int status;
        final String code;

        QuoteFailure(int status, String code) {
            super(code);
            this.status = status;
            this.code = code;
        }
    }

    @ExceptionHandler(QuoteFailure.class)
    ResponseEntity<ApiResponse<Void>> quoteFailure(QuoteFailure failure) {
        return ResponseEntity.status(failure.status).body(ApiResponse.error(failure.status,
                "Quote request rejected", Map.of("errorCode", failure.code)));
    }

    @ExceptionHandler(IdentityUnavailableException.class)
    ResponseEntity<ApiResponse<Void>> identityUnavailable() {
        return quoteFailure(new QuoteFailure(503, "CATALOG_IDENTITY_UNAVAILABLE"));
    }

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
        return ResponseEntity.ok(ApiResponse.success(calculate(selection, tenantId, branchId, true)));
    }

    private SalesQuoteResponse calculate(SalesQuoteSelectionService.Selection selection, UUID tenantId, UUID branchId, boolean legacy) {
        if (legacy && branchId != null) {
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
        if (legacy && prepAreaId == null) {
            throw new QuoteFailure(409, "ROUTING_NOT_CONFIGURED");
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
                optionQuotes,
                selection.productId(),
                selection.categoryId(),
                null,
                null
        );

        return response;
    }

    private void validateSecret(String supplied) {
        if (orderSecret != null && !orderSecret.isBlank()) {
            if (supplied == null || !MessageDigest.isEqual(orderSecret.getBytes(StandardCharsets.UTF_8),
                    supplied.getBytes(StandardCharsets.UTF_8))) {
                throw new UnauthorizedException("Invalid internal secret");
            }
        }
    }
}
