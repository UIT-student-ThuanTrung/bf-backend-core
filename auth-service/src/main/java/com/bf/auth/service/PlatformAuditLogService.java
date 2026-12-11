package com.bf.auth.service;

import com.bf.auth.dto.response.PageResponse;
import com.bf.auth.dto.response.PlatformAuditLogResponse;
import com.bf.auth.entity.enums.AuditAction;

import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public interface PlatformAuditLogService {

    void logTenantRead(
            UUID adminId, UUID tenantId, String operation, String ipAddress, String userAgent);

    /** Ghi nhận một hành động kiểm toán của Platform Administrator. */
    void logAction(
            UUID adminId,
            String adminUsername,
            AuditAction action,
            UUID targetTenantId,
            String reason,
            Map<String, Object> details,
            String ipAddress,
            String userAgent);

    /**
     * Tra cứu và lọc lịch sử kiểm toán theo hành động, gian hàng mục tiêu, quản trị viên và khoảng
     * thời gian.
     */
    PageResponse<PlatformAuditLogResponse> searchAuditLogs(
            AuditAction action,
            UUID targetTenantId,
            UUID adminId,
            Instant fromDate,
            Instant toDate,
            Pageable pageable);

    /** Xem thông tin chi tiết một bản ghi nhật ký kiểm toán. */
    PlatformAuditLogResponse getAuditLogDetail(UUID logId);

    /** Tra cứu toàn bộ lịch sử kiểm toán tác động lên một gian hàng cụ thể. */
    PageResponse<PlatformAuditLogResponse> getTenantAuditTrail(UUID tenantId, Pageable pageable);
}
