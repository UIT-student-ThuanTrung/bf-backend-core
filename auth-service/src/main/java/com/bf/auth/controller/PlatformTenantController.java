package com.bf.auth.controller;

import com.bf.auth.dto.request.ChangePlanRequest;
import com.bf.auth.dto.request.SupportAccessRequest;
import com.bf.auth.dto.request.UpdateTenantStatusRequest;
import com.bf.auth.dto.response.PageResponse;
import com.bf.auth.dto.response.PlatformAuditLogResponse;
import com.bf.auth.dto.response.SupportAccessResponse;
import com.bf.auth.dto.response.TenantDetailPlatformResponse;
import com.bf.auth.dto.response.TenantMetricsResponse;
import com.bf.auth.dto.response.TenantPlatformSummaryResponse;
import com.bf.auth.dto.response.TenantSupportAccessLogResponse;
import com.bf.auth.entity.enums.SubscriptionPlan;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.service.PlatformAuditLogService;
import com.bf.auth.service.PlatformSupportAccessService;
import com.bf.auth.service.PlatformTenantService;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/platform/tenants")
@RequiredArgsConstructor
@Tag(name = "US-58: Platform Tenant Management", description = "Quản lý danh sách gian hàng, khóa/mở khóa, đổi gói cước, chỉ số vận hành và cấp quyền truy cập hỗ trợ dành cho SUPER_ADMIN")
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="Invalid, expired or revoked access/session"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Tenant or support operation scope forbidden"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="Required access authority or transaction outcome unavailable")
})
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class PlatformTenantController {

    private final PlatformTenantService platformTenantService;
    private final PlatformSupportAccessService platformSupportAccessService;
    private final PlatformAuditLogService platformAuditLogService;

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

    @Operation(summary = "Cấp quyền truy cập hỗ trợ tạm thời vào dữ liệu gian hàng (Delegated Support Access)")
    @ApiResponses(@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="201",description="Persisted support session and required audit committed"))
    @PostMapping("/{tenantId:[0-9a-fA-F\\-]{36}}/support-access")
    public ResponseEntity<ApiResponse<SupportAccessResponse>> grantSupportAccess(
            @PathVariable UUID tenantId,
            @Valid @RequestBody SupportAccessRequest request,
            Authentication authentication,
            HttpServletRequest servletRequest
    ) {
        UUID adminId = UUID.fromString(authentication.getName());
        String ipAddress = getClientIp(servletRequest);
        String userAgent = getUserAgent(servletRequest);

        SupportAccessResponse response = platformSupportAccessService.grantSupportAccess(
                tenantId, request, adminId, ipAddress, userAgent
        );
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(response, "Delegated support access granted successfully"));
    }

    @Operation(summary = "Tra cứu lịch sử các phiên hỗ trợ kỹ thuật vào gian hàng")
    @GetMapping("/{tenantId:[0-9a-fA-F\\-]{36}}/support-sessions")
    public ResponseEntity<ApiResponse<PageResponse<TenantSupportAccessLogResponse>>> getSupportSessions(
            @PathVariable UUID tenantId,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable
    ) {
        PageResponse<TenantSupportAccessLogResponse> response = platformSupportAccessService.getSupportSessions(tenantId, pageable);
        return ResponseEntity.ok(ApiResponse.success(response, "Support access sessions retrieved successfully"));
    }

    @Operation(summary = "Thu hồi sớm phiên hỗ trợ kỹ thuật đang hoạt động")
    @DeleteMapping("/{tenantId:[0-9a-fA-F\\-]{36}}/support-sessions/{sessionId:[0-9a-fA-F\\-]{36}}")
    public ResponseEntity<ApiResponse<Void>> revokeSupportAccess(
            @PathVariable UUID tenantId,
            @PathVariable UUID sessionId,
            Authentication authentication,
            HttpServletRequest servletRequest
    ) {
        UUID adminId = UUID.fromString(authentication.getName());
        String ipAddress = getClientIp(servletRequest);
        String userAgent = getUserAgent(servletRequest);

        TenantContextHolder.runForTenant(tenantId, () ->
                platformSupportAccessService.revokeSupportAccess(sessionId, adminId, ipAddress, userAgent));
        return ResponseEntity.ok(ApiResponse.success(null, "Support access session revoked successfully"));
    }

    @Operation(summary = "Thu hồi sớm phiên hỗ trợ kỹ thuật trực tiếp theo mã session")
    @DeleteMapping("/support-sessions/{sessionId:[0-9a-fA-F\\-]{36}}")
    public ResponseEntity<ApiResponse<Void>> revokeSupportAccessDirect(
            @PathVariable UUID sessionId,
            Authentication authentication,
            HttpServletRequest servletRequest
    ) {
        UUID adminId = UUID.fromString(authentication.getName());
        String ipAddress = getClientIp(servletRequest);
        String userAgent = getUserAgent(servletRequest);

        platformSupportAccessService.revokeSupportAccess(sessionId, adminId, ipAddress, userAgent);
        return ResponseEntity.ok(ApiResponse.success(null, "Support access session revoked successfully"));
    }

    @Operation(summary = "Tra cứu nhật ký kiểm toán toàn bộ thao tác tác động lên gian hàng")
    @GetMapping("/{tenantId:[0-9a-fA-F\\-]{36}}/audit-logs")
    public ResponseEntity<ApiResponse<PageResponse<PlatformAuditLogResponse>>> getTenantAuditLogs(
            @PathVariable UUID tenantId,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable
    ) {
        PageResponse<PlatformAuditLogResponse> response = platformAuditLogService.getTenantAuditTrail(tenantId, pageable);
        return ResponseEntity.ok(ApiResponse.success(response, "Tenant audit trail retrieved successfully"));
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

