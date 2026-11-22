package com.bf.catalog.dto.response;

import com.bf.catalog.entity.enums.ProductStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "Thông tin chi tiết món ăn / sản phẩm trong thực đơn")
public record ProductResponse(
    @Schema(description = "ID món ăn (UUID)", example = "f5a6b7c8-7c2b-4c71-a7a3-e857f2a35344")
    UUID id,

    @Schema(description = "ID gian hàng sở hữu", example = "e27bb998-7c2b-4c71-a7a3-e857f2a35349")
    UUID tenantId,

    @Schema(description = "ID danh mục trực thuộc", example = "c0a80123-7c2b-4c71-a7a3-e857f2a35301")
    UUID categoryId,

    @Schema(description = "Tên danh mục", example = "Trà Sữa")
    String categoryName,

    @Schema(description = "Mã món ăn", example = "SP-TRASUATAC")
    String productCode,

    @Schema(description = "Tên món ăn", example = "Trà sữa Tắc")
    String productName,

    @Schema(description = "Giá bán niêm yết (VND)", example = "35000.0")
    BigDecimal price,

    @Schema(description = "Đơn vị tính", example = "Ly")
    String unit,

    @Schema(description = "Đường dẫn ảnh món", example = "https://cdn.example.com/images/tra-sua-tac.jpg")
    String imageUrl,

    @Schema(description = "Danh sách các biến thể kích cỡ")
    List<ProductVariantResponse> variants,

    @Schema(description = "Đánh dấu nếu đây là Topping bán kèm", example = "false")
    boolean isTopping,

    @Schema(description = "Trạng thái sẵn sàng phục vụ", example = "ACTIVE")
    ProductStatus status,

    @Schema(description = "Thời điểm tạo")
    Instant createdAt,

    @Schema(description = "Thời điểm cập nhật gần nhất")
    Instant updatedAt,

    @Schema(description = "Trạng thái khả dụng tại chi nhánh (true = đang bán, false = tạm hết)", example = "true")
    Boolean isAvailable,

    @Schema(description = "Lý do tạm hết món tại chi nhánh", example = "OUT_OF_STOCK")
    String unavailableReason
) {
    public ProductResponse(UUID id, UUID tenantId, UUID categoryId, String categoryName,
                           String productCode, String productName, BigDecimal price,
                           String unit, String imageUrl, List<ProductVariantResponse> variants,
                           boolean isTopping, ProductStatus status, Instant createdAt, Instant updatedAt) {
        this(id, tenantId, categoryId, categoryName, productCode, productName, price, unit, imageUrl,
             variants, isTopping, status, createdAt, updatedAt, true, null);
    }
}
