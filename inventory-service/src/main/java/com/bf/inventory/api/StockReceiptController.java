package com.bf.inventory.api;

import com.bf.common.dto.ApiResponse;
import com.bf.inventory.api.InventoryModels.Page;
import com.bf.inventory.api.PurchaseModels.Confirm;
import com.bf.inventory.api.PurchaseModels.DraftInput;
import com.bf.inventory.api.PurchaseModels.Quote;
import com.bf.inventory.api.PurchaseModels.Receipt;
import com.bf.inventory.api.PurchaseModels.ReceiptDrawer;
import com.bf.inventory.api.PurchaseModels.ReceiptSummary;
import com.bf.inventory.api.PurchaseModels.Settings;
import com.bf.inventory.api.PurchaseModels.Supplier;
import com.bf.inventory.api.PurchaseModels.SupplierInput;
import com.bf.inventory.security.InventoryIdentity;
import com.bf.inventory.service.PurchaseConfirmation;
import com.bf.inventory.service.PurchaseService;
import com.bf.inventory.service.ReceiptOutboxDispatcher;

import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class StockReceiptController {
    private final PurchaseService service;
    private final PurchaseConfirmation confirmation;

    private final ReceiptOutboxDispatcher dispatcher;

    public StockReceiptController(
            PurchaseService service, PurchaseConfirmation confirmation, ReceiptOutboxDispatcher dispatcher) {
        this.dispatcher = dispatcher;
        this.service = service;
        this.confirmation = confirmation;
    }

    @PostMapping("/suppliers")
    public ApiResponse<Supplier> supplier(
            @AuthenticationPrincipal InventoryIdentity who,
            @Valid @RequestBody SupplierInput request) {
        return ApiResponse.success(service.supplier(who, request));
    }

    @GetMapping("/suppliers")
    public ApiResponse<Page<Supplier>> suppliers(
            @AuthenticationPrincipal InventoryIdentity who,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(service.suppliers(who, page, size));
    }

    @GetMapping("/suppliers/{id}/payments")
    public ApiResponse<List<PurchaseService.SupplierPayment>> supplierPayments(
            @AuthenticationPrincipal InventoryIdentity who, @PathVariable UUID id) {
        return ApiResponse.success(service.payments(who, id));
    }

    @PostMapping("/suppliers/{id}/payments")
    public ApiResponse<PurchaseService.SupplierPayment> settleSupplier(
            @AuthenticationPrincipal InventoryIdentity who,
            @PathVariable UUID id,
            @RequestBody PurchaseService.Settlement input) {
        var payment = service.settle(who, id, input);
        // The payment has committed. Only send its own durable event, never other branch work.
        dispatcher.sendPayment(who, payment.paymentId());
        return ApiResponse.success(payment);
    }

    @GetMapping("/suppliers/{id}/debt")
    public ApiResponse<PurchaseService.SupplierDebt> debt(
            @AuthenticationPrincipal InventoryIdentity who, @PathVariable UUID id) {
        return ApiResponse.success(service.debt(who, id));
    }

    @GetMapping("/inventory/receipt-settings")
    public ApiResponse<Settings> settings(@AuthenticationPrincipal InventoryIdentity who) {
        return ApiResponse.success(service.settings(who));
    }

    @PutMapping("/inventory/receipt-settings")
    public ApiResponse<Settings> settings(
            @AuthenticationPrincipal InventoryIdentity who, @Valid @RequestBody Settings request) {
        return ApiResponse.success(service.settings(who, request));
    }

    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "201",
            description = "Receipt draft created or identical create replay",
            useReturnTypeSchema = true,
            headers = {
                @Header(name = "Location", schema = @Schema(type = "string")),
                @Header(name = "ETag", schema = @Schema(type = "string"))
            })
    @PostMapping("/stock-receipts")
    public ResponseEntity<ApiResponse<Receipt>> create(
            @AuthenticationPrincipal InventoryIdentity who,
            @RequestHeader("Idempotency-Key") UUID key,
            @Valid @RequestBody DraftInput input) {
        var receipt = service.create(who, key, input);
        return ResponseEntity.created(URI.create("/api/v1/stock-receipts/" + receipt.receiptId()))
                .eTag(PurchaseService.etag(receipt))
                .body(ApiResponse.created(receipt, "Draft created"));
    }

    @GetMapping("/stock-receipts/drawers")
    public ApiResponse<List<ReceiptDrawer>> receiptDrawers(
            @AuthenticationPrincipal InventoryIdentity who) {
        return ApiResponse.success(service.drawers(who));
    }

    @GetMapping("/stock-receipts")
    public ApiResponse<Page<ReceiptSummary>> list(
            @AuthenticationPrincipal InventoryIdentity who,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(service.list(who, status, page, size));
    }

    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "Receipt with current version",
            useReturnTypeSchema = true,
            headers = @Header(name = "ETag", schema = @Schema(type = "string")))
    @GetMapping("/stock-receipts/{id}")
    public ResponseEntity<ApiResponse<Receipt>> get(
            @AuthenticationPrincipal InventoryIdentity who, @PathVariable UUID id) {
        var receipt = service.get(who, id);
        return ResponseEntity.ok()
                .eTag(PurchaseService.etag(receipt))
                .body(ApiResponse.success(receipt));
    }

    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "Receipt with current version",
            useReturnTypeSchema = true,
            headers = @Header(name = "ETag", schema = @Schema(type = "string")))
    @PutMapping("/stock-receipts/{id}")
    public ResponseEntity<ApiResponse<Receipt>> put(
            @AuthenticationPrincipal InventoryIdentity who,
            @PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String etag,
            @Valid @RequestBody DraftInput input) {
        var receipt = service.replace(who, id, etag, input);
        return ResponseEntity.ok()
                .eTag(PurchaseService.etag(receipt))
                .body(ApiResponse.success(receipt));
    }

    @PostMapping("/stock-receipts/{id}/copy")
    public ApiResponse<Receipt> copy(
            @AuthenticationPrincipal InventoryIdentity who,
            @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key) {
        return ApiResponse.success(service.copy(who, id, key));
    }

    @GetMapping("/stock-receipts/{id}/quote")
    public ApiResponse<Quote> quote(
            @AuthenticationPrincipal InventoryIdentity who, @PathVariable UUID id) {
        return ApiResponse.success(service.quote(who, id));
    }

    @PostMapping("/stock-receipts/{id}/confirm")
    public ApiResponse<Receipt> confirm(
            @AuthenticationPrincipal InventoryIdentity who,
            @PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String etag,
            @Valid @RequestBody Confirm input) {
        return ApiResponse.success(confirmation.confirm(who, id, etag, input));
    }
}
