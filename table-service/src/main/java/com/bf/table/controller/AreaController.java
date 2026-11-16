package com.bf.table.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.table.dto.request.CreateAreaRequest;
import com.bf.table.dto.request.UpdateAreaRequest;
import com.bf.table.dto.response.AreaResponse;
import com.bf.table.service.AreaService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/areas")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Area Management", description = "APIs for managing dining areas / floors (Area)")
public class AreaController {

    private final AreaService areaService;

    @Operation(summary = "Get area list with table counts", description = "Returns dining areas for a branch with available and total table counts.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER')")
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<AreaResponse>>> getAreas(
            @Parameter(description = "Branch identifier (optional if provided via X-Branch-Id header)")
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        List<AreaResponse> response = areaService.getAreas(branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Area list retrieved successfully"));
    }

    @Operation(summary = "Create dining area / floor", description = "Owner or Manager creates a new dining area for the branch.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AreaResponse>> createArea(
            @Valid @RequestBody CreateAreaRequest request,
            @Parameter(description = "Branch identifier")
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        AreaResponse response = areaService.createArea(request, branchId);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(response, "Area created successfully"));
    }

    @Operation(summary = "Update dining area / floor", description = "Owner or Manager updates dining area details.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AreaResponse>> updateArea(
            @PathVariable("id") UUID id,
            @Valid @RequestBody UpdateAreaRequest request,
            @Parameter(description = "Branch identifier")
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        AreaResponse response = areaService.updateArea(id, request, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Area updated successfully"));
    }

    @Operation(summary = "Delete or deactivate dining area", description = "Soft deletes dining area if no tables are currently occupied or in service.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @DeleteMapping(value = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> deleteArea(
            @PathVariable("id") UUID id,
            @Parameter(description = "Branch identifier")
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        areaService.deleteArea(id, branchId);
        return ResponseEntity.ok(ApiResponse.success(null, "Area deleted successfully"));
    }
}
