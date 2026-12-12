package com.bf.catalog.dto.request;

import com.bf.catalog.entity.enums.ProductStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Schema(description = "Yêu cầu tạo món ăn / Topping mới")
public record CreateProductRequest(
        @Schema(description = "ID nhóm danh mục trực thuộc", example = "c0a80123-7c2b-4c71-a7a3-e857f2a35301")
        @NotNull(message = "Category ID is required")
        UUID categoryId,

        @Schema(
            description = "Mã món ăn duy nhất trong quán (để trống để hệ thống tự sinh SP-001)",
            example = "SP-TRASUATAC")
        @Pattern(regexp = "^$|^[a-zA-Z0-9_-]{2,50}$", message = "Product code must be 2-50 alphanumeric characters")
        String productCode,

        @Schema(description = "Tên món ăn / sản phẩm", example = "Trà sữa Tắc")
        @NotBlank(message = "Product name is required")
        @Size(max = 150, message = "Product name must not exceed 150 characters")
        String productName,

        @Schema(description = "Giá bán niêm yết (VND)", example = "35000.0")
        @NotNull(message = "Price is required")
        @DecimalMin(value = "0.0", message = "Price must not be negative")
        BigDecimal price,

        @Schema(description = "Đơn vị tính", example = "Ly")
        @NotBlank(message = "Unit is required")
        @Size(max = 30, message = "Unit must not exceed 30 characters")
        String unit,

        @Schema(description = "Đường dẫn hình ảnh món ăn", example = "https://cdn.example.com/images/tra-sua-tac.jpg")
        @Size(max = 255, message = "Image URL must not exceed 255 characters")
        String imageUrl,

        @Schema(description = "Danh sách các kích cỡ / biến thể khởi tạo (để trống sẽ tự tạo biến thể DEFAULT)")
        @Valid
        List<VariantRequest> variants,

        @Schema(description = "Đánh dấu nếu đây là Topping bán kèm", example = "false")
        Boolean isTopping,

        @Schema(description = "Trạng thái sẵn sàng phục vụ (mặc định ACTIVE nếu để trống)", example = "ACTIVE")
        ProductStatus status
) {
    public CreateProductRequest(
            UUID categoryId,
            String productCode,
            String productName,
            BigDecimal price,
            String unit,
            String imageUrl,
            List<VariantRequest> variants,
            Boolean isTopping) {
        this(categoryId, productCode, productName, price, unit, imageUrl, variants, isTopping, null);
    }
}
