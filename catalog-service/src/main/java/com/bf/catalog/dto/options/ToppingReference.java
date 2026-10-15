package com.bf.catalog.dto.options;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.UUID;

@Schema(description = "Topping bán kèm được gán cho món ăn")
public record ToppingReference(
    @Schema(description = "ID món Topping (UUID)", example = "a1b2c3d4-e5f6-7890-abcd-ef1234567890")
    @NotNull(message = "Topping product ID is required")
    UUID toppingProductId,

    @Schema(description = "Mã Topping", example = "TOP-TRAN-CHAU-DEN")
    String toppingCode,

    @Schema(description = "Tên Topping", example = "Trân châu đen")
    String toppingName,

    @Schema(description = "Giá bán của Topping (VND)", example = "8000.0")
    BigDecimal price
) {}
