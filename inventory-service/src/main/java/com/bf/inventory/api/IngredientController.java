package com.bf.inventory.api;

import com.bf.common.dto.ApiResponse;
import com.bf.inventory.api.InventoryModels.CreateIngredient;
import com.bf.inventory.api.InventoryModels.Ingredient;
import com.bf.inventory.api.InventoryModels.Opening;
import com.bf.inventory.api.InventoryModels.Page;
import com.bf.inventory.api.InventoryModels.PatchIngredient;
import com.bf.inventory.api.InventoryModels.Receipt;
import com.bf.inventory.security.InventoryIdentity;
import com.bf.inventory.service.InventoryService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponses;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/ingredients")
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "400",
            description = "Invalid input"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "401",
            description = "Verified identity/tenant missing"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "403",
            description = "Insufficient role or branch context"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "404",
            description = "Ingredient not found in current tenant"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "409",
            description = "Duplicate name warning or inventory conflict"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "412",
            description = "If-Match is stale"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "428",
            description = "If-Match is missing"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "503",
            description = "Runtime DB role bypasses RLS or database unavailable")
})
public class IngredientController {
    private final InventoryService service;

    public IngredientController(InventoryService service) {
        this.service = service;
    }

    @Operation(summary = "US-40 UC-08 List tenant ingredients")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "Tenant ingredients page")
    @GetMapping
    public ApiResponse<Page<Ingredient>> list(
            @AuthenticationPrincipal InventoryIdentity who,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(required = false) Boolean isActive,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(service.list(who, q, isActive, page, size));
    }

    @Operation(summary = "US-40 UC-08 Read ingredient including hidden historical ingredients")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "Ingredient with current ETag")
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<Ingredient>> get(
            @AuthenticationPrincipal InventoryIdentity who, @PathVariable UUID id) {
        var i = service.get(who, id);
        return ResponseEntity.ok().eTag(InventoryService.etag(i)).body(ApiResponse.success(i));
    }

    @Operation(summary = "US-40 UC-08 Create raw ingredient")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "201",
            description = "Ingredient created; Location and ETag identify the new resource")
    @PostMapping
    public ResponseEntity<ApiResponse<Ingredient>> create(
            @AuthenticationPrincipal InventoryIdentity who,
            @Valid @RequestBody CreateIngredient request) {
        var i = service.create(who, request);
        return ResponseEntity.created(URI.create("/api/v1/ingredients/" + i.ingredientId()))
                .eTag(InventoryService.etag(i))
                .body(ApiResponse.created(i, "Ingredient created"));
    }

    @Operation(summary = "US-40 UC-08 Update name, threshold or visibility with If-Match")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "Updated ingredient with current ETag")
    @PatchMapping("/{id}")
    public ResponseEntity<ApiResponse<Ingredient>> patch(
            @AuthenticationPrincipal InventoryIdentity who,
            @PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String match,
            @Valid @RequestBody PatchIngredient request) {
        var i = service.patch(who, id, match, request);
        return ResponseEntity.ok().eTag(InventoryService.etag(i)).body(ApiResponse.success(i));
    }

    @Operation(
            summary = "US-40 UC-08 Confirm opening stock once for current verified branch",
            description =
                    "quantity and unitCost are per base unit. Repeating confirmKey with the same"
                        + " content returns the original receipt; changed content or an already"
                        + " initialized branch conflicts. No cashflow payment is created by opening"
                        + " stock.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "Opening stock receipt, including idempotent replay")
    @PostMapping("/{id}/opening-stock")
    public ApiResponse<Receipt> opening(
            @AuthenticationPrincipal InventoryIdentity who,
            @PathVariable UUID id,
            @Valid @RequestBody Opening request) {
        return ApiResponse.success(service.opening(who, id, request));
    }
}
