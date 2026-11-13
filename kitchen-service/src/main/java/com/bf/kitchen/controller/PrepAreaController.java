package com.bf.kitchen.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.kitchen.dto.request.AssignMappingRequest;
import com.bf.kitchen.dto.request.CreatePrepAreaRequest;
import com.bf.kitchen.dto.request.UpdatePrepAreaRequest;
import com.bf.kitchen.dto.response.PrepAreaMappingResponse;
import com.bf.kitchen.dto.response.PrepAreaResponse;
import com.bf.kitchen.service.PrepAreaMappingService;
import com.bf.kitchen.service.PrepAreaService;
import com.bf.kitchen.service.StaffAssignmentService;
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
@RequestMapping("/api/v1/kitchen/prep-areas")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Kitchen Prep Area Management", description = "APIs for managing kitchen and bar preparation areas, hardware printers, and KDS devices (US-39)")
public class PrepAreaController {

    private final PrepAreaService prepAreaService;
    private final PrepAreaMappingService prepAreaMappingService;
    private final StaffAssignmentService staffAssignmentService;

    @Operation(summary = "Get my authorized stations", description = "Retrieves stations accessible by the current KITCHEN staff or manager for KDS login (QĐ-11).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN')")
    @GetMapping(value = "/my-stations", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<PrepAreaResponse>>> getMyStations(
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        List<PrepAreaResponse> response = staffAssignmentService.getMyStations(branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "My stations retrieved successfully"));
    }

    @Operation(summary = "Get preparation areas", description = "Retrieves active prep areas (Kitchen, Bar, etc.) for a branch.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN')")
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<PrepAreaResponse>>> getPrepAreas(
            @Parameter(description = "Branch identifier (optional if provided via X-Branch-Id header)")
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        List<PrepAreaResponse> response = prepAreaService.getPrepAreas(branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Prep areas retrieved successfully"));
    }

    @Operation(summary = "Get prep area details", description = "Retrieves details of a specific prep area by ID.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN')")
    @GetMapping(value = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<PrepAreaResponse>> getPrepAreaById(
            @PathVariable("id") UUID id,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        PrepAreaResponse response = prepAreaService.getPrepAreaById(id, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Prep area details retrieved successfully"));
    }

    @Operation(summary = "Create preparation area", description = "Owner or Manager sets up a new prep area with printer and KDS configuration.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<PrepAreaResponse>> createPrepArea(
            @Valid @RequestBody CreatePrepAreaRequest request,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        PrepAreaResponse response = prepAreaService.createPrepArea(request, branchId);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(response, "Prep area created successfully"));
    }

    @Operation(summary = "Update preparation area", description = "Owner or Manager updates prep area info, printer settings, or changes the default station.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<PrepAreaResponse>> updatePrepArea(
            @PathVariable("id") UUID id,
            @Valid @RequestBody UpdatePrepAreaRequest request,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        PrepAreaResponse response = prepAreaService.updatePrepArea(id, request, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Prep area updated successfully"));
    }

    @Operation(summary = "Delete or deactivate preparation area", description = "Soft deletes prep area. Default area cannot be deleted.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @DeleteMapping(value = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> deletePrepArea(
            @PathVariable("id") UUID id,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        prepAreaService.deletePrepArea(id, branchId);
        return ResponseEntity.ok(ApiResponse.success(null, "Prep area deleted successfully"));
    }

    @Operation(summary = "Get dish mappings for a prep area", description = "Retrieves dishes and categories mapped to this preparation area.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @GetMapping(value = "/{id}/mappings", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<com.bf.kitchen.dto.response.PrepAreaMappingResponse>>> getMappings(
            @PathVariable("id") UUID id,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        List<com.bf.kitchen.dto.response.PrepAreaMappingResponse> response = prepAreaMappingService.getMappings(id, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Prep area mappings retrieved successfully"));
    }

    @Operation(summary = "Assign dishes or categories to prep area", description = "Maps products or categories to this prep area with priority.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @PostMapping(value = "/{id}/mappings", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<com.bf.kitchen.dto.response.PrepAreaMappingResponse>>> assignMappings(
            @PathVariable("id") UUID id,
            @Valid @RequestBody com.bf.kitchen.dto.request.AssignMappingRequest request,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        List<com.bf.kitchen.dto.response.PrepAreaMappingResponse> response = prepAreaMappingService.assignMappings(id, request, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Dishes and categories assigned successfully"));
    }

    @Operation(summary = "Remove dish or category mapping", description = "Unassigns a product or category from this prep area.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @DeleteMapping(value = "/{id}/mappings/{mappingId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> deleteMapping(
            @PathVariable("id") UUID id,
            @PathVariable("mappingId") UUID mappingId,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        prepAreaMappingService.deleteMapping(id, mappingId, branchId);
        return ResponseEntity.ok(ApiResponse.success(null, "Mapping removed successfully"));
    }
}
