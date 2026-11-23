package com.bf.table.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.table.dto.request.CreateTableRequest;
import com.bf.table.dto.request.TableLockRequest;
import com.bf.table.dto.request.TableStatusUpdateRequest;
import com.bf.table.dto.request.UpdateTablePositionsRequest;
import com.bf.table.dto.request.UpdateTableRequest;
import com.bf.table.dto.response.DiningTableResponse;
import com.bf.table.dto.response.TableLockResponse;
import com.bf.table.dto.response.TableOverviewResponse;
import com.bf.table.dto.response.TableQrResponse;
import com.bf.table.service.TableService;
import com.bf.table.service.TableLockService.LockStoreUnavailableException;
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
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/tables")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Dining Table Management", description = "APIs for managing dining table layouts, statuses, and real-time operations (US-07, US-26)")
public class TableController {

    private final TableService tableService;

    @Operation(summary = "Get table layout overview snapshot", description = "Provides full snapshot of dining areas, table list, statuses, temporary total amounts, and occupied durations.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER')")
    @GetMapping(value = "/overview", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<TableOverviewResponse>> getOverview(
            @Parameter(description = "Branch identifier (optional if provided via X-Branch-Id header)")
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        TableOverviewResponse response = tableService.getOverview(branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Table overview retrieved successfully"));
    }

    @Operation(summary = "Get dining table details", description = "Retrieves details of a dining table by ID.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER')")
    @GetMapping(value = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<DiningTableResponse>> getTableById(
            @PathVariable("id") UUID id,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        DiningTableResponse response = tableService.getTableById(id, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Table details retrieved successfully"));
    }

    @Operation(summary = "Create dining table", description = "Owner or Manager adds a new dining table to an area (US-26).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<DiningTableResponse>> createTable(
            @Valid @RequestBody CreateTableRequest request,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        DiningTableResponse response = tableService.createTable(request, branchId);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(response, "Table created successfully"));
    }

    @Operation(summary = "Update dining table", description = "Owner or Manager updates table name, capacity, coordinates, or area (US-26).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<DiningTableResponse>> updateTable(
            @PathVariable("id") UUID id,
            @Valid @RequestBody UpdateTableRequest request,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        DiningTableResponse response = tableService.updateTable(id, request, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Table updated successfully"));
    }

    @Operation(summary = "Delete or deactivate dining table", description = "Soft deletes dining table. Constraint: Cannot delete table with active guests (US-26).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @DeleteMapping(value = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> deleteTable(
            @PathVariable("id") UUID id,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        tableService.deleteTable(id, branchId);
        return ResponseEntity.ok(ApiResponse.success(null, "Table deleted or deactivated successfully"));
    }

    @Operation(summary = "Batch update table positions (Layout arrange)", description = "Saves posX and posY coordinates from drag-and-drop actions on Web Admin (US-26).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @PatchMapping(value = "/layout", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<DiningTableResponse>>> updateTablePositions(
            @Valid @RequestBody UpdateTablePositionsRequest request,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        List<DiningTableResponse> response = tableService.updateTablePositions(request, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Table layout positions updated successfully"));
    }

    @Operation(summary = "Get table ordering QR code", description = "Provides QR code URL and payload for table-ordering printout or display (US-62 P3).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER')")
    @GetMapping(value = "/{id}/qr", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<TableQrResponse>> getTableQr(
            @PathVariable("id") UUID id,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        TableQrResponse response = tableService.getTableQr(id, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Table QR code retrieved successfully"));
    }

    @Operation(summary = "Update table status manually", description = "For Cashier / Waiter / Manager to update table status (e.g., cleared back to AVAILABLE).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER')")
    @PatchMapping(value = "/{id}/status", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<DiningTableResponse>> updateTableStatus(
            @PathVariable("id") UUID id,
            @Valid @RequestBody TableStatusUpdateRequest request,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        DiningTableResponse response = tableService.updateTableStatus(id, request, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Table status updated successfully"));
    }

    @Operation(summary = "Temporary table soft-lock", description = "Advisory lock owned by the verified user. Client lockedBy is compatibility input. TTL defaults to60s;renew via the same endpoint.503 means the Redis outcome is unknown.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER')")
    @PostMapping(value = "/{id}/lock", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<TableLockResponse>> lockTable(
            @PathVariable("id") UUID id,
            @Valid @RequestBody TableLockRequest request,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        TableLockResponse response = tableService.lockTable(id, request, branchId);
        if (!response.locked()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(ApiResponse.error(HttpStatus.CONFLICT.value(), response.message()));
        }
        return ResponseEntity.ok(ApiResponse.success(response, response.message()));
    }

    @Operation(summary = "Release table lock (Unlock)", description = "Releases only the verified user own lock. Optional lockedBy is not authority. Missing lock is idempotent;503 means the outcome is unknown.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER')")
    @DeleteMapping(value = "/{id}/lock", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> unlockTable(
            @PathVariable("id") UUID id,
            @RequestParam(value = "lockedBy", required = false) String lockedBy,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        tableService.unlockTable(id, lockedBy, branchId);
        return ResponseEntity.ok(ApiResponse.success(null, "Table unlocked successfully"));
    }
    @ExceptionHandler(LockStoreUnavailableException.class)
    public ResponseEntity<ApiResponse<Void>> lockOutcomeUnknown(LockStoreUnavailableException failure) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiResponse.error(HttpStatus.SERVICE_UNAVAILABLE.value(), failure.getMessage()));
    }
}
