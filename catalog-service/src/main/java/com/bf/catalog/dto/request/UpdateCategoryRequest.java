package com.bf.catalog.dto.request;

import com.bf.catalog.entity.enums.CategoryStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@Schema(description = "Yêu cầu cập nhật thông tin danh mục món ăn")
public record UpdateCategoryRequest(
    @Schema(description = "Mã danh mục duy nhất trong quán (để trống nếu không muốn đổi)", example = "DM-TRASUA")
    @Pattern(regexp = "^[a-zA-Z0-9_-]{2,30}$", message = "Category code must be 2-30 alphanumeric characters")
    String categoryCode,

    @Schema(description = "Tên danh mục hiển thị", example = "Trà Sữa Đặc Biệt")
    @NotBlank(message = "Category name is required")
    @Size(max = 100, message = "Category name must not exceed 100 characters")
    String categoryName,

    @Schema(description = "Mô tả danh mục", example = "Các món trà sữa đặc sắc")
    @Size(max = 255, message = "Description must not exceed 255 characters")
    String description,

    @Schema(description = "Thứ tự hiển thị trên menu POS", example = "1")
    Integer displayOrder,

    @Schema(description = "Trạng thái danh mục", example = "ACTIVE")
    CategoryStatus status
) {}
