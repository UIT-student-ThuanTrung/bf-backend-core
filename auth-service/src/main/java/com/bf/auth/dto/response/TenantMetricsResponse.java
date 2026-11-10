package com.bf.auth.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Map;

@Schema(description = "Thống kê chỉ số gian hàng trên toàn nền tảng")
public record TenantMetricsResponse(
        @Schema(description = "Tổng số gian hàng", example = "150")
        long totalTenants,

        @Schema(description = "Số gian hàng đang hoạt động", example = "130")
        long activeTenants,

        @Schema(description = "Số gian hàng đang bị khóa tạm thời", example = "12")
        long suspendedTenants,

        @Schema(description = "Số gian hàng ngưng hoạt động", example = "8")
        long inactiveTenants,

        @Schema(description = "Phân bổ số lượng theo từng gói cước dịch vụ")
        Map<String, Long> planDistribution
) {}
