package com.bf.auth.controller;

import com.bf.auth.dto.request.ResolveTenantRequest;
import com.bf.auth.dto.response.ApiResponse;
import com.bf.auth.dto.response.TenantInfoResponse;
import com.bf.auth.service.TenantResolutionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth/tenants")
@RequiredArgsConstructor
@Tag(name = "US-03: Tenant Resolution", description = "Đăng nhập Chặng 1: Xác định và kiểm tra cửa hàng làm việc trên thiết bị dùng chung (POS, KDS, Kho)")
public class TenantResolutionController {

    private final TenantResolutionService tenantResolutionService;

    /**
     * US-03 [Stage 1 Login]: Resolve and verify store by tenant code on shared devices (POS/KDS)
     */
    @Operation(
            summary = "Xác định và kiểm tra mã gian hàng (Resolve Tenant)",
            description = "Người dùng nhập mã gian hàng (tenant_code). Hệ thống kiểm tra mã tồn tại và đang ACTIVE, trả về thông tin cửa hàng để client lưu LocalStorage."
    )
    @PostMapping("/resolve")
    public ResponseEntity<ApiResponse<TenantInfoResponse>> resolveTenant(
            @Valid @RequestBody ResolveTenantRequest request
    ) {
        TenantInfoResponse response = tenantResolutionService.resolveTenant(request);
        return ResponseEntity.ok(ApiResponse.success(response, "Store verified successfully"));
    }
}
