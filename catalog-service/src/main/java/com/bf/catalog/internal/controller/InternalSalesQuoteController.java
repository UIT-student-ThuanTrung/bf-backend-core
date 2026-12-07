package com.bf.catalog.internal.controller;

import com.bf.catalog.dto.request.SalesQuoteRequest;
import com.bf.catalog.dto.response.SalesQuoteResponse;
import com.bf.catalog.dto.request.QuoteV2Request;
import com.bf.catalog.dto.response.QuoteFacts;
import com.bf.catalog.exception.QuoteFailure;
import com.bf.catalog.service.SalesQuoteService;
import com.bf.catalog.service.impl.SalesQuotePreparationService.IdentityUnavailableException;
import com.bf.catalog.config.OrderRoutingSecurityConfig;
import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.UnauthorizedException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ExceptionHandler;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.Map;

@RestController
@RequestMapping("/internal/catalog")
@RequiredArgsConstructor
@Tag(name = "Internal Sales Quote", description = "Internal APIs for order-service to verify price, VAT and options quote")
public class InternalSalesQuoteController {

    private final SalesQuoteService salesQuoteService;

    @Value("${catalog.order-secret:catalog-internal-secret}")
    private String orderSecret;

    @PostMapping(value = "/v2/sales-quote",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Catalog-authoritative quote facts for Order",
            security = @SecurityRequirement(name = "orderRoutingService"))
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
        return ResponseEntity.ok(ApiResponse.success(salesQuoteService.quoteV2(request)));
    }

    @ExceptionHandler(QuoteFailure.class)
    ResponseEntity<ApiResponse<Void>> quoteFailure(QuoteFailure failure) {
        return ResponseEntity.status(failure.status()).body(ApiResponse.error(failure.status(),
                "Quote request rejected", Map.of("errorCode", failure.getMessage())));
    }

    @ExceptionHandler(IdentityUnavailableException.class)
    ResponseEntity<ApiResponse<Void>> identityUnavailable() {
        return quoteFailure(new QuoteFailure(503, "CATALOG_IDENTITY_UNAVAILABLE"));
    }

    @Operation(summary = "Get verified sales quote for order item (Internal)")
    @PostMapping(value = "/sales-quote",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<SalesQuoteResponse>> getSalesQuote(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody SalesQuoteRequest request) {

        validateSecret(internalSecret);
        if (tenantId == null) {
            throw new UnauthorizedException("Missing X-Tenant-Id header");
        }

        return ResponseEntity.ok(ApiResponse.success(salesQuoteService.quote(tenantId, branchId, request)));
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
