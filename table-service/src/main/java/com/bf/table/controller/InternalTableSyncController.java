package com.bf.table.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.UnauthorizedException;
import com.bf.table.dto.request.InternalTableSyncRequest;
import com.bf.table.dto.response.DiningTableResponse;
import com.bf.table.service.TableService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/internal/v1/tables")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Internal Table Synchronization", description = "API nội bộ dành cho order-service gọi qua RestClient để đồng bộ trạng thái bàn")
public class InternalTableSyncController {

    private final TableService tableService;

    @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}")
    private String expectedInternalSecret;

    @Operation(summary = "Đồng bộ trạng thái bàn từ đơn hàng (Internal)",
            description = "Được gọi từ order-service qua Spring RestClient khi có sự kiện mở đơn, in tạm tính, thanh toán hoặc hủy đơn.")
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
        return ResponseEntity.ok(ApiResponse.success(response, "Đồng bộ trạng thái bàn thành công"));
    }
}
