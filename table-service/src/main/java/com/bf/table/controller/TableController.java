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
@RequestMapping("/api/v1/tables")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Dining Table Management", description = "Các API quản lý sơ đồ bàn ăn và trạng thái phục vụ (US-07, US-26)")
public class TableController {

    private final TableService tableService;

    @Operation(summary = "Lấy toàn bộ sơ đồ bàn (Overview Snapshot)", description = "Cung cấp bức tranh toàn cảnh các khu vực, danh sách bàn, trạng thái, tổng tiền tạm tính và thời gian khách ngồi.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER')")
    @GetMapping(value = "/overview", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<TableOverviewResponse>> getOverview(
            @Parameter(description = "Mã chi nhánh (Tùy chọn nếu có trong header X-Branch-Id)")
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        TableOverviewResponse response = tableService.getOverview(branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Lấy sơ đồ bàn thành công"));
    }

    @Operation(summary = "Xem chi tiết một bàn ăn", description = "Lấy thông tin chi tiết của một bàn ăn theo ID.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER')")
    @GetMapping(value = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<DiningTableResponse>> getTableById(
            @PathVariable("id") UUID id,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        DiningTableResponse response = tableService.getTableById(id, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Lấy thông tin bàn thành công"));
    }

    @Operation(summary = "Tạo mới bàn ăn", description = "Chủ quán hoặc Quản lý thêm bàn mới vào một khu vực (US-26).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<DiningTableResponse>> createTable(
            @Valid @RequestBody CreateTableRequest request,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        DiningTableResponse response = tableService.createTable(request, branchId);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(response, "Tạo bàn ăn thành công"));
    }

    @Operation(summary = "Cập nhật thông tin bàn ăn", description = "Chủ quán hoặc Quản lý sửa tên bàn, sức chứa, toạ độ, khu vực của bàn (US-26).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<DiningTableResponse>> updateTable(
            @PathVariable("id") UUID id,
            @Valid @RequestBody UpdateTableRequest request,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        DiningTableResponse response = tableService.updateTable(id, request, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Cập nhật bàn ăn thành công"));
    }

    @Operation(summary = "Xóa hoặc ẩn bàn ăn", description = "Xóa hoặc ẩn bàn ăn. Ràng buộc: Không được xóa bàn đang có khách (US-26).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @DeleteMapping(value = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> deleteTable(
            @PathVariable("id") UUID id,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        tableService.deleteTable(id, branchId);
        return ResponseEntity.ok(ApiResponse.success(null, "Xóa hoặc ẩn bàn ăn thành công"));
    }

    @Operation(summary = "Cập nhật vị trí nhiều bàn (Sắp xếp sơ đồ bàn)", description = "Lưu lại toạ độ posX, posY khi kéo thả bàn trên Web Admin (US-26).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @PatchMapping(value = "/layout", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<DiningTableResponse>>> updateTablePositions(
            @Valid @RequestBody UpdateTablePositionsRequest request,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        List<DiningTableResponse> response = tableService.updateTablePositions(request, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Cập nhật vị trí sơ đồ bàn thành công"));
    }

    @Operation(summary = "Lấy mã QR đặt món của bàn", description = "Cung cấp URL và payload mã QR để in hoặc hiển thị tại bàn cho khách tự gọi món (US-62 P3).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER')")
    @GetMapping(value = "/{id}/qr", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<TableQrResponse>> getTableQr(
            @PathVariable("id") UUID id,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        TableQrResponse response = tableService.getTableQr(id, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Lấy thông tin mã QR bàn thành công"));
    }

    @Operation(summary = "Cập nhật trạng thái bàn thủ công", description = "Dành cho Thu ngân / Phục vụ / Quản lý chuyển trạng thái bàn (VD: Dọn bàn xong chuyển về AVAILABLE).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER')")
    @PatchMapping(value = "/{id}/status", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<DiningTableResponse>> updateTableStatus(
            @PathVariable("id") UUID id,
            @Valid @RequestBody TableStatusUpdateRequest request,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        DiningTableResponse response = tableService.updateTableStatus(id, request, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Cập nhật trạng thái bàn thành công"));
    }

    @Operation(summary = "Giữ bàn tạm thời (Soft-Lock)", description = "Ngăn chặn 2 thu ngân cùng thao tác mở 1 bàn ăn. Có TTL 60s và heartbeat gia hạn.")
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

    @Operation(summary = "Giải phóng giữ bàn (Unlock)", description = "Giải phóng bàn khi thu ngân thoát popup hoặc hủy thao tác chọn món.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER')")
    @DeleteMapping(value = "/{id}/lock", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> unlockTable(
            @PathVariable("id") UUID id,
            @RequestParam(value = "lockedBy", required = false) String lockedBy,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        tableService.unlockTable(id, lockedBy, branchId);
        return ResponseEntity.ok(ApiResponse.success(null, "Giải phóng giữ bàn thành công"));
    }
}
