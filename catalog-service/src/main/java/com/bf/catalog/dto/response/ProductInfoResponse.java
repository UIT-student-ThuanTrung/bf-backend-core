package com.bf.catalog.dto.response;

import com.bf.catalog.dto.options.OptionsConfig;
import com.bf.catalog.entity.enums.ProductStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "Thông tin chi tiết món ăn / sản phẩm trong thực đơn")
public record ProductInfoResponse(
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

    @Schema(description = "Cấu hình tùy chọn món (Size, Đường, Đá, Topping, Ghi chú)")
    OptionsConfig optionsConfig,

    @Schema(description = "Đánh dấu nếu đây là Topping bán kèm", example = "false")
    boolean isTopping,

    @Schema(description = "Trạng thái sẵn sàng phục vụ", example = "ACTIVE")
    ProductStatus status,

    @Schema(description = "Thời điểm tạo")
    Instant createdAt,

    @Schema(description = "Thời điểm cập nhật gần nhất")
    Instant updatedAt
) {}
