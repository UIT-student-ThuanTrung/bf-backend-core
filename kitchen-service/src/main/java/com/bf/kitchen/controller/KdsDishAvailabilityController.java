package com.bf.kitchen.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.security.BranchSecurityResolver;
import com.bf.kitchen.dto.request.MarkDishOutOfStockRequest;
import com.bf.kitchen.dto.response.DishAvailabilityResponse;
import com.bf.kitchen.dto.response.PrepAreaDishStatusResponse;
import com.bf.kitchen.service.KdsDishAvailabilityService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/kitchen")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "KDS Dish Availability", description = "Quản lý báo tạm hết món / mở lại phục vụ trực tiếp từ màn hình KDS (US-12, EP04)")
public class KdsDishAvailabilityController {

    private final KdsDishAvailabilityService dishAvailabilityService;

    @Operation(summary = "Báo tạm ngưng phục vụ món ngay trên màn hình KDS (US-12)",
            description = "Barista/Đầu bếp bấm giữ món trên KDS để báo tạm ngưng phục vụ. Hệ thống cập nhật trạng thái chi nhánh, tự động khóa món trên POS và phát cảnh báo real-time.")
    @PostMapping("/dishes/{productId}/out-of-stock")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<DishAvailabilityResponse>> markDishOutOfStock(
            @Parameter(description = "ID món ăn", required = true)
            @PathVariable UUID productId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId,
            @RequestHeader(value = "X-User-Name", required = false) String actorNameHeader,
            @Valid @RequestBody MarkDishOutOfStockRequest request) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        String actorName = resolveActorName(actorNameHeader);

        DishAvailabilityResponse response = dishAvailabilityService.markDishOutOfStock(
                effectiveBranchId, productId, request, actorId, actorName);

        String message = String.format("Đã báo tạm ngưng món '%s'. Có %d đơn nháp bị ảnh hưởng.",
                response.getProductName(), response.getAffectedDraftOrdersCount());

        return ResponseEntity.ok(ApiResponse.success(response, message));
    }

    @Operation(summary = "Mở lại phục vụ món ăn thủ công từ KDS (US-12)",
            description = "Barista/Đầu bếp mở lại phục vụ khi có thêm nguyên liệu, mở khóa ngay lập tức trên Web POS.")
    @PostMapping("/dishes/{productId}/resume")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<DishAvailabilityResponse>> resumeDish(
            @Parameter(description = "ID món ăn", required = true)
            @PathVariable UUID productId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId,
            @RequestHeader(value = "X-User-Name", required = false) String actorNameHeader) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        String actorName = resolveActorName(actorNameHeader);

        DishAvailabilityResponse response = dishAvailabilityService.resumeDish(
                effectiveBranchId, productId, actorId, actorName);

        return ResponseEntity.ok(ApiResponse.success(response, "Đã mở lại phục vụ món '" + response.getProductName() + "'"));
    }

    @Operation(summary = "Tra cứu trạng thái món ăn tại chi nhánh",
            description = "Xem trạng thái phục vụ và số lượng đơn nháp đang bị ảnh hưởng")
    @GetMapping("/dishes/{productId}")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN', 'CASHIER', 'WAITER')")
    public ResponseEntity<ApiResponse<DishAvailabilityResponse>> getDishAvailability(
            @PathVariable UUID productId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        DishAvailabilityResponse response = dishAvailabilityService.getDishAvailability(effectiveBranchId, productId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @Operation(summary = "Lấy trạng thái phục vụ của toàn bộ món thuộc một khu vực chế biến",
            description = "Hiển thị danh sách món ăn thuộc trạm (Bếp/Bar) kèm nhãn 'Đang bán' hoặc 'Tạm hết'")
    @GetMapping("/prep-areas/{prepAreaId}/dishes-status")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN', 'CASHIER', 'WAITER')")
    public ResponseEntity<ApiResponse<List<PrepAreaDishStatusResponse>>> getDishesStatusByPrepArea(
            @PathVariable UUID prepAreaId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        List<PrepAreaDishStatusResponse> response = dishAvailabilityService.getDishesStatusByPrepArea(
                effectiveBranchId, prepAreaId);
        return ResponseEntity.ok(ApiResponse.success(response, "Lấy danh sách món trạm chế biến thành công"));
    }

    private String resolveActorName(String actorNameHeader) {
        if (actorNameHeader != null && !actorNameHeader.isBlank()) {
            return actorNameHeader.trim();
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getName() != null && !auth.getName().isBlank()) {
            String role = auth.getAuthorities().stream()
                    .map(GrantedAuthority::getAuthority)
                    .findFirst()
                    .orElse("STAFF");
            return role.replace("ROLE_", "") + " (" + auth.getName() + ")";
        }
        return "Kitchen Staff";
    }
}
