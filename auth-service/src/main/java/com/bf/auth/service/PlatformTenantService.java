package com.bf.auth.service;

import com.bf.auth.dto.request.ChangePlanRequest;
import com.bf.auth.dto.request.UpdateTenantStatusRequest;
import com.bf.auth.dto.response.TenantDetailPlatformResponse;
import com.bf.auth.dto.response.TenantLockPreparationResponse;
import com.bf.auth.dto.response.TenantMetricsResponse;
import com.bf.auth.dto.response.TenantPlatformSummaryResponse;
import com.bf.auth.entity.enums.SubscriptionPlan;
import com.bf.auth.entity.enums.TenantStatus;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.UUID;

public interface PlatformTenantService {

    /** Tra cứu và phân trang danh sách gian hàng với bộ lọc từ khóa, trạng thái, gói cước. */
    Page<TenantPlatformSummaryResponse> getTenants(
            String search, TenantStatus status, SubscriptionPlan plan, Pageable pageable);

    /**
     * Lấy thông tin chi tiết của một gian hàng, thông tin chủ quán và trạng thái phiên hỗ trợ kỹ
     * thuật.
     */
    TenantDetailPlatformResponse getTenantDetail(UUID tenantId);

    TenantLockPreparationResponse prepareTenantLock(
            UUID tenantId,
            UpdateTenantStatusRequest request,
            UUID adminId,
            String ipAddress,
            String userAgent);

    /**
     * Khóa hoặc mở khóa một gian hàng. ACTIVE -> SUSPENDED/INACTIVE requires the prepared
     * five-minute single-use proof. Status, durable PostgreSQL revocation and audit commit
     * together. Unlocking never restores JWTs issued before the lock.
     */
    TenantPlatformSummaryResponse updateTenantStatus(
            UUID tenantId,
            UpdateTenantStatusRequest request,
            UUID adminId,
            String ipAddress,
            String userAgent);

    /** Thay đổi gói cước dịch vụ và thời hạn hết hạn của gian hàng kèm ghi nhận audit log. */
    TenantPlatformSummaryResponse updateSubscriptionPlan(
            UUID tenantId,
            ChangePlanRequest request,
            UUID adminId,
            String ipAddress,
            String userAgent);

    /**
     * Thống kê tổng quan số lượng gian hàng hoạt động, khóa, ngưng hoạt động và phân bổ theo gói
     * cước.
     */
    TenantMetricsResponse getTenantMetrics();
}
