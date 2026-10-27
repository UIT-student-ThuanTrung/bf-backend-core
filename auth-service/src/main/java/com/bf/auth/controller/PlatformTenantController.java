package com.bf.auth.controller;

import com.bf.auth.dto.request.ChangePlanRequest;
import com.bf.auth.dto.request.UpdateTenantStatusRequest;
import com.bf.auth.dto.response.PageResponse;
import com.bf.auth.dto.response.TenantDetailPlatformResponse;
import com.bf.auth.dto.response.TenantMetricsResponse;
import com.bf.auth.dto.response.TenantPlatformSummaryResponse;
import com.bf.auth.entity.enums.SubscriptionPlan;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.service.PlatformTenantService;
import com.bf.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/platform/tenants")
@RequiredArgsConstructor
@Tag(name = "US-58: Platform Tenant Management", description = "Quản lý danh sách gian hàng, khóa/mở khóa, đổi gói cước và chỉ số vận hành dành cho SUPER_ADMIN")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class PlatformTenantController {

    private final PlatformTenantService platformTenantService;

    @Operation(summary = "Tìm kiếm và phân trang danh sách gian hàng trên toàn nền tảng")
    @GetMapping
    public ResponseEntity<ApiResponse<PageResponse<TenantPlatformSummaryResponse>>> getTenants(
            @RequestParam(required = false) String search,
            @RequestParam(required = false) TenantStatus status,
            @RequestParam(required = false) SubscriptionPlan plan,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable
    ) {
        Page<TenantPlatformSummaryResponse> page = platformTenantService.getTenants(search, status, plan, pageable);
        return ResponseEntity.ok(ApiResponse.success(PageResponse.from(page), "Tenants retrieved successfully"));
    }

    @Operation(summary = "Thống kê chỉ số gian hàng toàn hệ thống")
    @GetMapping("/metrics")
    public ResponseEntity<ApiResponse<TenantMetricsResponse>> getTenantMetrics() {
        TenantMetricsResponse metrics = platformTenantService.getTenantMetrics();
        return ResponseEntity.ok(ApiResponse.success(metrics, "Tenant metrics retrieved successfully"));
    }

    @Operation(summary = "Xem thông tin chi tiết của một gian hàng")
    @GetMapping("/{tenantId:[0-9a-fA-F\\-]{36}}")
    public ResponseEntity<ApiResponse<TenantDetailPlatformResponse>> getTenantDetail(
            @PathVariable UUID tenantId
    ) {
        TenantDetailPlatformResponse detail = platformTenantService.getTenantDetail(tenantId);
        return ResponseEntity.ok(ApiResponse.success(detail, "Tenant detail retrieved successfully"));
    }

    @Operation(summary = "Khóa hoặc mở khóa gian hàng (có hiệu lực tức thì)")
    @PutMapping("/{tenantId:[0-9a-fA-F\\-]{36}}/status")
    public ResponseEntity<ApiResponse<TenantPlatformSummaryResponse>> updateTenantStatus(
            @PathVariable UUID tenantId,
            @Valid @RequestBody UpdateTenantStatusRequest request,
            Authentication authentication,
            HttpServletRequest servletRequest
    ) {
        UUID adminId = UUID.fromString(authentication.getName());
        String ipAddress = getClientIp(servletRequest);
        String userAgent = getUserAgent(servletRequest);

        TenantPlatformSummaryResponse response = platformTenantService.updateTenantStatus(
                tenantId, request, adminId, ipAddress, userAgent
        );
        String message = request.status() == TenantStatus.ACTIVE ? "Tenant unlocked successfully" : "Tenant locked successfully";
        return ResponseEntity.ok(ApiResponse.success(response, message));
    }

    @Operation(summary = "Thay đổi gói cước dịch vụ của gian hàng")
    @PutMapping("/{tenantId:[0-9a-fA-F\\-]{36}}/subscription")
    public ResponseEntity<ApiResponse<TenantPlatformSummaryResponse>> updateSubscriptionPlan(
            @PathVariable UUID tenantId,
            @Valid @RequestBody ChangePlanRequest request,
            Authentication authentication,
            HttpServletRequest servletRequest
    ) {
        UUID adminId = UUID.fromString(authentication.getName());
        String ipAddress = getClientIp(servletRequest);
        String userAgent = getUserAgent(servletRequest);

        TenantPlatformSummaryResponse response = platformTenantService.updateSubscriptionPlan(
                tenantId, request, adminId, ipAddress, userAgent
        );
        return ResponseEntity.ok(ApiResponse.success(response, "Subscription plan updated successfully"));
    }

    private String getClientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].trim();
        }
        return request.getRemoteAddr() != null ? request.getRemoteAddr() : "127.0.0.1";
    }

    private String getUserAgent(HttpServletRequest request) {
        String ua = request.getHeader("User-Agent");
        return (ua != null && !ua.isBlank()) ? ua : "Unknown";
    }
}
