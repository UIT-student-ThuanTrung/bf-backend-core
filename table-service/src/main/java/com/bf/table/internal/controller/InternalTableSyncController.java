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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

@Hidden
@RestController
@RequestMapping("/internal/v1/tables")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Internal Table Synchronization", description = "Internal APIs for order-service to synchronize table status via RestClient")
public class InternalTableSyncController {

    private final TableService tableService;

    @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:}}")
    private String expectedInternalSecret;

    @Value("${table.order-secret:${ORDER_TABLE_SECRET:}}")
    private String orderSecret;

    @Operation(summary = "Synchronize table status from order (Internal)",
            description = "Called by order-service via Spring RestClient when order opened, bill printed, payment completed or cancelled.")
    @PutMapping(value = "/{id}/sync-status", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<DiningTableResponse>> syncTableStatus(
            @PathVariable("id") UUID tableId,
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody InternalTableSyncRequest request) {

        if (!matchesSecret(expectedInternalSecret, internalSecret)) {
            log.warn("[SECURITY ALERT] Rejecting unauthorized internal table sync request for tableId: {}", tableId);
            throw new UnauthorizedException("Unauthorized: Missing or invalid internal gateway/service secret");
        }

        DiningTableResponse response = tableService.syncTableFromOrder(tableId, request, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Table status synchronized successfully"));
    }

    public record VerifyTableRequest(@jakarta.validation.constraints.NotNull UUID tableId) {}

    @Operation(summary = "Verify table availability (Internal)", description = "Called by order-service before creating order draft")
    @PostMapping(value = "/verify-table", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<TableService.TableAuthority>> verifyTable(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody VerifyTableRequest request) {

        validateInternalSecret(internalSecret);
        if (tenantId == null || branchId == null) {
            throw new UnauthorizedException("Missing tenant or branch header");
        }
        var auth = tableService.verifyTable(request.tableId(), tenantId, branchId);
        return ResponseEntity.ok(ApiResponse.success(auth));
    }

    @Operation(summary = "Receive table event with epoch fence (Internal)", description = "Called by order-service outbox to project table status")
    @PostMapping(value = "/receive", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<TableService.DurableAck>> receiveTableEvent(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody TableService.TableEventRequest request) {

        validateInternalSecret(internalSecret);
        if (tenantId == null || branchId == null) {
            throw new UnauthorizedException("Missing tenant or branch header");
        }
        var ack = tableService.receiveTableEvent(request, tenantId, branchId);
        return ResponseEntity.ok(ApiResponse.success(ack));
    }

    private void validateInternalSecret(String internalSecret) {
        if (!matchesSecret(orderSecret, internalSecret)
                || matchesSecret(expectedInternalSecret, orderSecret)) {
            log.warn("[SECURITY ALERT] Rejecting unauthorized internal table request");
            throw new UnauthorizedException("Unauthorized: Missing or invalid internal secret");
        }
    }

    private static boolean matchesSecret(String expected, String supplied) {
        return expected != null && !expected.isBlank() && supplied != null && !supplied.isBlank()
                && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8));
    }
}
