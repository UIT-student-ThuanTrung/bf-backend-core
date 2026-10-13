package com.bf.catalog.dto.response;

import com.bf.catalog.entity.enums.CategoryStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "Thông tin chi tiết danh mục món ăn")
public record CategoryResponse(
    @Schema(description = "ID danh mục (UUID)", example = "c0a80123-7c2b-4c71-a7a3-e857f2a35301")
    UUID id,

    @Schema(description = "ID gian hàng sở hữu", example = "e27bb998-7c2b-4c71-a7a3-e857f2a35349")
    UUID tenantId,

    @Schema(description = "Mã danh mục", example = "DM-TRASUA")
    String categoryCode,

    @Schema(description = "Tên danh mục", example = "Trà Sữa")
    String categoryName,

    @Schema(description = "Mô tả danh mục", example = "Các món trà sữa pha chế tươi mỗi ngày")
    String description,

    @Schema(description = "Thứ tự hiển thị trên menu POS", example = "1")
    int displayOrder,

    @Schema(description = "Trạng thái danh mục", example = "ACTIVE")
    CategoryStatus status,

    @Schema(description = "Thời điểm tạo")
    Instant createdAt,

    @Schema(description = "Thời điểm cập nhật gần nhất")
    Instant updatedAt
) {}
