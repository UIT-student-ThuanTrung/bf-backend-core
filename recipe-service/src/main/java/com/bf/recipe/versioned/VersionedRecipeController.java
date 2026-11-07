package com.bf.recipe.versioned;

import com.bf.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import static com.bf.recipe.versioned.RecipeApi.*;

@RestController @RequestMapping("/api/v1/recipes") @RequiredArgsConstructor @Validated
public class VersionedRecipeController {
    private final VersionedRecipeService service;

    @PostMapping("/owners/{ownerType}/{ownerId}/versions")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER')")
    @Operation(summary = "Phát hành phiên bản công thức cho Size hoặc Topping (UC-07)",
            description = "Không ghi đè phiên bản cũ. Công thức Size xác nhận DISPLAY_ONLY hoặc ADJUSTS_BASE cho mỗi nhóm có tùy chọn thường; ADJUSTS_BASE phải cấu hình NO_CHANGE hoặc SET_QUANTITIES cho mỗi lựa chọn. effectiveFrom mặc định thời điểm lưu. INGREDIENT thuộc P2, chưa hỗ trợ.")
    public ApiResponse<RecipeResponse> publish(@PathVariable RecipeOwnerType ownerType, @PathVariable UUID ownerId,
            @Valid @RequestBody PublishRequest request) {
        return ApiResponse.success(service.publish(ownerType, ownerId, request));
    }

    @GetMapping("/owners/{ownerType}/{ownerId}")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','KITCHEN')")
    @Operation(summary = "Lấy công thức có hiệu lực theo thời điểm")
    public ApiResponse<RecipeResponse> current(@PathVariable RecipeOwnerType ownerType, @PathVariable UUID ownerId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant at) {
        return ApiResponse.success(service.current(ownerType, ownerId, at));
    }

    @GetMapping("/owners/{ownerType}/{ownerId}/versions")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER')")
    @Operation(summary = "Lịch sử phiên bản công thức")
    public ApiResponse<List<RecipeResponse>> history(@PathVariable RecipeOwnerType ownerType, @PathVariable UUID ownerId) {
        return ApiResponse.success(service.history(ownerType, ownerId));
    }

    @GetMapping("/variants/{variantId}/deductions")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Dự toán nguyên liệu cho Size và tùy chọn được chọn",
            description = "optionItemIds là toàn bộ lựa chọn tường minh trên mỗi phần món; các phần trong quantity dùng chung tập lựa chọn. Kiểm tra nhóm chọn một/nhiều và min/max. Điều chỉnh công thức nền trước hao hụt/quy đổi, rồi cộng Topping riêng. Chỉ dự toán, không ghi/giữ tồn kho. Thiếu mapping trả cảnh báo và bỏ phần dự toán nền, không giả định giữ nguyên. Không tự chọn mặc định.")
    public ApiResponse<PreviewResponse> preview(@PathVariable UUID variantId,
            @RequestParam(defaultValue = "1") @Positive BigDecimal quantity,
            @RequestParam(required = false) List<UUID> optionItemIds,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant at) {
        return ApiResponse.success(service.preview(variantId, quantity, optionItemIds, at));
    }
}
