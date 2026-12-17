package com.bf.inventory.production;

import com.bf.common.dto.ApiResponse;
import com.bf.inventory.api.InventoryException;
import com.bf.inventory.dto.request.SaleConsumptionReversalRequest;
import com.bf.inventory.production.ProductionModels.Consumption;
import com.bf.inventory.production.ProductionModels.Document;
import com.bf.inventory.security.InventoryIdentity;
import com.bf.inventory.service.SaleConsumptionReversalService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Trusted Order ingress. No public/manual endpoint can impersonate the business trigger. */
@RestController
@RequestMapping("/internal/inventory/consumptions")
public class ConsumptionController {
    private final ProductionService service;
    private final ProductionRecipeClient recipes;
    private final SaleConsumptionReversalService reversals;

    public ConsumptionController(
            ProductionService service,
            ProductionRecipeClient recipes,
            SaleConsumptionReversalService reversals) {
        this.service = service;
        this.recipes = recipes;
        this.reversals = reversals;
    }

    @PostMapping
    public ApiResponse<Document> post(
            @AuthenticationPrincipal InventoryIdentity who,
            @Valid @RequestBody Consumption request) {
        if (request.hasSourceMetadata()) {
            throw new InventoryException(400, "INVALID_SOURCE_METADATA", "Use the sequenced consumption endpoint");
        }
        return postConsumption(who, request);
    }

    @PostMapping("/refund-waste")
    public ApiResponse<Document> refundWaste(
            @AuthenticationPrincipal InventoryIdentity who,
            @Valid @RequestBody ProductionModels.RefundWaste request) {
        return ApiResponse.success(service.refundWaste(who, request));
    }

    @PostMapping("/waste")
    public ApiResponse<Document> cancellationWaste(
            @AuthenticationPrincipal InventoryIdentity who,
            @Valid @RequestBody ProductionModels.CancellationWaste request) {
        return ApiResponse.success(service.cancellationWaste(who, request));
    }

    @PostMapping("/sequenced")
    public ApiResponse<Document> postSequenced(
            @AuthenticationPrincipal InventoryIdentity who,
            @Valid @RequestBody Consumption request) {
        if (!request.sequenced()) {
            throw new InventoryException(400, "INVALID_SOURCE_METADATA", "Epoch, sequence and event ID are required");
        }
        return postConsumption(who, request);
    }

    private ApiResponse<Document> postConsumption(InventoryIdentity who, Consumption request) {
        var prior = service.priorConsumption(who, request);
        if (prior != null) {
            return ApiResponse.success(prior);
        }
        // No database transaction held across HTTP.
        var snapshot = recipes.consumption(who, request);
        return ApiResponse.success(service.consume(who, request, snapshot));
    }

    @PostMapping("/reverse")
    public ApiResponse<Document> reverse(
            @AuthenticationPrincipal InventoryIdentity who,
            @Valid @RequestBody SaleConsumptionReversalRequest request) {
        return ApiResponse.success(reversals.reverseSale(who, request));
    }
}
