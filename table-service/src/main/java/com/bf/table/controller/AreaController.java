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
@Tag(name = "Area Management", description = "Các API quản lý khu vực / tầng phục vụ (Area)")
public class AreaController {

    private final AreaService areaService;

    @Operation(summary = "Lấy danh sách khu vực và số lượng bàn", description = "Trả về danh sách khu vực thuộc chi nhánh kèm thông tin số lượng bàn trống / tổng số bàn.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER')")
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<AreaResponse>>> getAreas(
            @Parameter(description = "Mã định danh chi nhánh (Tùy chọn nếu đã có trong header X-Branch-Id)")
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        List<AreaResponse> response = areaService.getAreas(branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Lấy danh sách khu vực thành công"));
    }

    @Operation(summary = "Tạo mới khu vực / tầng", description = "Chủ quán hoặc Quản lý thiết lập khu vực bàn mới cho chi nhánh.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AreaResponse>> createArea(
            @Valid @RequestBody CreateAreaRequest request,
            @Parameter(description = "Mã định danh chi nhánh")
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        AreaResponse response = areaService.createArea(request, branchId);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(response, "Tạo khu vực thành công"));
    }

    @Operation(summary = "Cập nhật khu vực / tầng", description = "Chủ quán hoặc Quản lý cập nhật thông tin khu vực bàn.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AreaResponse>> updateArea(
            @PathVariable("id") UUID id,
            @Valid @RequestBody UpdateAreaRequest request,
            @Parameter(description = "Mã định danh chi nhánh")
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        AreaResponse response = areaService.updateArea(id, request, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Cập nhật khu vực thành công"));
    }

    @Operation(summary = "Xóa hoặc ẩn khu vực", description = "Xóa (ẩn mềm) khu vực bàn nếu không còn bàn nào có khách đang phục vụ.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @DeleteMapping(value = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> deleteArea(
            @PathVariable("id") UUID id,
            @Parameter(description = "Mã định danh chi nhánh")
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        areaService.deleteArea(id, branchId);
        return ResponseEntity.ok(ApiResponse.success(null, "Xóa khu vực thành công"));
    }
}
