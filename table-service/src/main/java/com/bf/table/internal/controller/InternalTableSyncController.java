package com.bf.table.internal.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.UnauthorizedException;
import com.bf.table.dto.response.DiningTableResponse;
import com.bf.table.internal.dto.InternalTableSyncRequest;
import com.bf.table.service.TableService;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@Hidden
@RestController
@RequestMapping("/internal/v1/tables")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Internal Table Synchronization", description = "Internal APIs for order-service to synchronize table status via RestClient")
public class InternalTableSyncController {

    private final TableService tableService;

    @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}")
    private String expectedInternalSecret;

    @Operation(summary = "Synchronize table status from order (Internal)",
            description = "Called by order-service via Spring RestClient when order opened, bill printed, payment completed or cancelled.")
    @PutMapping(value = "/{id}/sync-status", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<DiningTableResponse>> syncTableStatus(
            @PathVariable("id") UUID tableId,
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody InternalTableSyncRequest request) {

        if (expectedInternalSecret != null && !expectedInternalSecret.isBlank()
                && !expectedInternalSecret.equals(internalSecret)) {
            log.warn("[SECURITY ALERT] Rejecting unauthorized internal table sync request for tableId: {}", tableId);
            throw new UnauthorizedException("Unauthorized: Missing or invalid internal gateway/service secret");
        }

        DiningTableResponse response = tableService.syncTableFromOrder(tableId, request, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Table status synchronized successfully"));
    }
}
