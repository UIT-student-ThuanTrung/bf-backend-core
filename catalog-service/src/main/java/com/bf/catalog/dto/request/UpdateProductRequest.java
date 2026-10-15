package com.bf.catalog.dto.request;

import com.bf.catalog.dto.options.OptionsConfig;
import com.bf.catalog.entity.enums.ProductStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.UUID;

@Schema(description = "Yêu cầu cập nhật món ăn")
public record UpdateProductRequest(
    @Schema(description = "ID nhóm danh mục trực thuộc")
    UUID categoryId,

    @Schema(description = "Mã món ăn duy nhất trong quán (để trống nếu không muốn đổi)", example = "SP-TRASUATAC")
    @Pattern(regexp = "^[a-zA-Z0-9_-]{2,50}$", message = "Product code must be 2-50 alphanumeric characters")
    String productCode,

    @Schema(description = "Tên món ăn", example = "Trà sữa Tắc Khổng Lồ")
    @NotBlank(message = "Product name is required")
    @Size(max = 150, message = "Product name must not exceed 150 characters")
    String productName,

    @Schema(description = "Giá bán niêm yết (VND)", example = "39000.0")
    @NotNull(message = "Price is required")
    @DecimalMin(value = "0.0", message = "Price must not be negative")
    BigDecimal price,

    @Schema(description = "Đơn vị tính", example = "Ly")
    @NotBlank(message = "Unit is required")
    @Size(max = 30, message = "Unit must not exceed 30 characters")
    String unit,

    @Schema(description = "Đường dẫn hình ảnh món ăn")
    @Size(max = 255, message = "Image URL must not exceed 255 characters")
    String imageUrl,

    @Schema(description = "Cấu hình tùy chọn món dạng JSONB")
    @Valid
    OptionsConfig optionsConfig,

    @Schema(description = "Đánh dấu nếu đây là Topping bán kèm")
    Boolean isTopping,

    @Schema(description = "Trạng thái kinh doanh", example = "ACTIVE")
    ProductStatus status
) {}
