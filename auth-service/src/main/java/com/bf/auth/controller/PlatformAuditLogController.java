package com.bf.auth.controller;

import com.bf.auth.dto.response.PageResponse;
import com.bf.auth.dto.response.PlatformAuditLogResponse;
import com.bf.auth.entity.enums.AuditAction;
import com.bf.auth.service.PlatformAuditLogService;
import com.bf.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/platform/audit-logs")
@RequiredArgsConstructor
@Tag(name = "US-58: Platform Audit Log Query", description = "Truy vấn và giám sát nhật ký kiểm toán hành vi của quản trị viên nền tảng (SUPER_ADMIN)")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class PlatformAuditLogController {

    private final PlatformAuditLogService platformAuditLogService;

    @Operation(summary = "Tìm kiếm và phân trang nhật ký kiểm toán toàn nền tảng")
    @GetMapping
    public ResponseEntity<ApiResponse<PageResponse<PlatformAuditLogResponse>>> searchAuditLogs(
            @RequestParam(required = false) AuditAction action,
            @RequestParam(required = false) UUID targetTenantId,
            @RequestParam(required = false) UUID adminId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant toDate,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable
    ) {
        PageResponse<PlatformAuditLogResponse> response = platformAuditLogService.searchAuditLogs(
                action, targetTenantId, adminId, fromDate, toDate, pageable
        );
        return ResponseEntity.ok(ApiResponse.success(response, "Platform audit logs retrieved successfully"));
    }

    @Operation(summary = "Xem chi tiết một bản ghi nhật ký kiểm toán")
    @GetMapping("/{id:[0-9a-fA-F\\-]{36}}")
    public ResponseEntity<ApiResponse<PlatformAuditLogResponse>> getAuditLogDetail(
            @PathVariable UUID id
    ) {
        PlatformAuditLogResponse response = platformAuditLogService.getAuditLogDetail(id);
        return ResponseEntity.ok(ApiResponse.success(response, "Platform audit log detail retrieved successfully"));
    }
}

