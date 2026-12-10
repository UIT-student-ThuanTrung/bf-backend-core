package com.bf.inventory.production;

import com.bf.common.dto.ApiResponse;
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
