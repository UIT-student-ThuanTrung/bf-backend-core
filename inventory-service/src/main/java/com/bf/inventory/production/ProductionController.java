package com.bf.inventory.production;

import com.bf.common.dto.ApiResponse;
import com.bf.inventory.api.InventoryException;
import com.bf.inventory.production.ProductionModels.Batch;
import com.bf.inventory.production.ProductionModels.ConfirmInput;
import com.bf.inventory.production.ProductionModels.Deficit;
import com.bf.inventory.production.ProductionModels.Document;
import com.bf.inventory.production.ProductionModels.DraftInput;
import com.bf.inventory.production.ProductionModels.Lot;
import com.bf.inventory.production.ProductionModels.Reversal;
import com.bf.inventory.production.ProductionModels.Waste;
import com.bf.inventory.security.InventoryIdentity;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/inventory")
public class ProductionController {
    private final ProductionService service;
    private final ProductionRecipeClient recipes;

    public ProductionController(ProductionService service, ProductionRecipeClient recipes) {
        this.service = service;
        this.recipes = recipes;
    }

    @PostMapping("/production-batches")
    public ResponseEntity<ApiResponse<Batch>> create(
            @AuthenticationPrincipal InventoryIdentity who,
            @Valid @RequestBody DraftInput request) {
        if (who == null
                || !Set.of("OWNER", "MANAGER").contains(who.role())
                || who.branchId() == null) {
            throw new InventoryException(403, "Production write access required");
        }
        var b = service.create(who, request, recipes.production(who, request.recipeId()));
        return ResponseEntity.ok().eTag(ProductionService.etag(b)).body(ApiResponse.success(b));
    }

    @GetMapping("/production-batches/{id}")
    public ResponseEntity<ApiResponse<Batch>> batch(
            @AuthenticationPrincipal InventoryIdentity w, @PathVariable UUID id) {
        var b = service.batch(w, id);
        return ResponseEntity.ok().eTag(ProductionService.etag(b)).body(ApiResponse.success(b));
    }

    @PostMapping("/production-batches/{id}/confirm")
    public ApiResponse<Document> confirm(
            @AuthenticationPrincipal InventoryIdentity w,
            @PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String match,
            @Valid @RequestBody ConfirmInput input) {
        return ApiResponse.success(service.confirm(w, id, match, input));
    }

    @DeleteMapping("/production-batches/{id}")
    public ApiResponse<Void> cancel(
            @AuthenticationPrincipal InventoryIdentity w,
            @PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String match) {
        service.cancel(w, id, match);
        return ApiResponse.success(null);
    }

    @PostMapping("/production-batches/{id}/reverse")
    public ApiResponse<Document> reverse(
            @AuthenticationPrincipal InventoryIdentity w,
            @PathVariable UUID id,
            @Valid @RequestBody Reversal input) {
        return ApiResponse.success(service.reverse(w, id, input));
    }

    @GetMapping("/processing-documents/{id}")
    public ApiResponse<Document> document(
            @AuthenticationPrincipal InventoryIdentity w, @PathVariable UUID id) {
        return ApiResponse.success(service.document(w, id));
    }

    @GetMapping("/expiry-lots")
    public ApiResponse<ExpiryModels.Overview> expiryLots(
            @AuthenticationPrincipal InventoryIdentity w) {
        return ApiResponse.success(service.expiryLots(w));
    }

    @PostMapping("/expiry-requests")
    public ApiResponse<ExpiryModels.Request> proposeExpiry(
            @AuthenticationPrincipal InventoryIdentity w,
            @Valid @RequestBody ExpiryModels.Proposal input) {
        return ApiResponse.success(service.proposeExpiry(w, input));
    }

    @PostMapping("/expiry-requests/{id}/decision")
    public ApiResponse<ExpiryModels.Request> decideExpiry(
            @AuthenticationPrincipal InventoryIdentity w,
            @PathVariable UUID id,
            @Valid @RequestBody ExpiryModels.Decision input) {
        return ApiResponse.success(service.decideExpiry(w, id, input));
    }

    @GetMapping("/production-lots")
    public ApiResponse<List<Lot>> lots(
            @AuthenticationPrincipal InventoryIdentity w, @RequestParam UUID ingredientId) {
        return ApiResponse.success(service.lots(w, ingredientId));
    }

    @PostMapping("/production-lots/{id}/waste")
    public ApiResponse<Document> waste(
            @AuthenticationPrincipal InventoryIdentity w,
            @PathVariable UUID id,
            @Valid @RequestBody Waste input) {
        return ApiResponse.success(service.waste(w, id, input));
    }

    @GetMapping("/production-deficits")
    public ApiResponse<List<Deficit>> deficits(@AuthenticationPrincipal InventoryIdentity w) {
        return ApiResponse.success(service.deficits(w));
    }

    @PostMapping("/production-deficits/reconcile")
    public ApiResponse<Void> reconcile(
            @AuthenticationPrincipal InventoryIdentity w, @RequestParam UUID ingredientId) {
        service.reconcile(w, ingredientId);
        return ApiResponse.success(null);
    }

    @PostMapping("/production-costs/reconcile")
    public ApiResponse<Integer> costs(@AuthenticationPrincipal InventoryIdentity w) {
        return ApiResponse.success(service.resolveCosts(w));
    }
}
