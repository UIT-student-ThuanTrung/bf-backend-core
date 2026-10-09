package com.bf.catalog.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "ProductResponse", description = "Dữ liệu chi tiết sản phẩm / món ăn trong thực đơn")
public class ProductResponse {

    @Schema(description = "ID định danh sản phẩm", example = "1")
    private Long id;

    @Schema(description = "Tên món ăn / sản phẩm", example = "Special Phở Bò")
    private String name;

    @Schema(description = "Giá bán niêm yết (VND)", example = "65000.0")
    private BigDecimal price;

    @Schema(description = "Trạng thái sẵn sàng phục vụ", example = "AVAILABLE", allowableValues = {"AVAILABLE", "OUT_OF_STOCK", "DISCONTINUED"})
    private String status;

    @Schema(description = "Mô tả chi tiết món ăn", example = "Traditional Vietnamese beef noodle soup")
    private String description;
}

