package com.bf.recipe.service;

import com.bf.recipe.dto.MaterialDeductionDto;
import com.bf.recipe.dto.RecipeDetailDto;
import com.bf.recipe.dto.SaveProductRecipeCommand;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Interface nghiệp vụ quản lý công thức định lượng nguyên liệu thô (BOM - Bill of Materials).
 */
public interface RecipeService {

    /**
     * Thiết lập hoặc thay thế toàn bộ công thức định lượng cho một món ăn.
     * Thao tác đảm bảo tính nguyên tử (Atomic Replacement) trong 1 Transaction.
     *
     * @param command Thông tin món và danh sách các nguyên liệu định lượng
     * @return Chi tiết công thức đã lưu kèm thông tin làm giàu (Enriched DTO)
     */
    RecipeDetailDto saveOrUpdateRecipe(SaveProductRecipeCommand command);

    /**
     * Tra cứu chi tiết công thức định lượng của một món ăn theo ID.
     *
     * @param sellingProductId ID món ăn cần tra cứu
     * @return Optional chứa chi tiết công thức (hoặc empty nếu món chưa thiết lập công thức)
     */
    Optional<RecipeDetailDto> getRecipeBySellingProductId(UUID sellingProductId);

    /**
     * Xóa toàn bộ công thức định lượng của một món ăn.
     *
     * @param sellingProductId ID món ăn
     */
    void deleteRecipeBySellingProductId(UUID sellingProductId);

    /**
     * Xóa một nguyên liệu thành phần khỏi công thức của món ăn.
     *
     * @param sellingProductId ID món ăn
     * @param rawMaterialId    ID nguyên liệu cần xóa
     */
    void deleteRecipeItem(UUID sellingProductId, UUID rawMaterialId);

    /**
     * Tính toán danh sách nguyên liệu và số lượng thực tế cần trừ trong kho khi bán một lượng món ăn nhất định.
     *
     * @param sellingProductId ID món ăn
     * @param orderQuantity    Số lượng món bán ra (ví dụ: 2 phần, 3 ly)
     * @return Danh sách chi tiết số lượng trừ kho cho từng nguyên liệu thô
     */
    List<MaterialDeductionDto> calculateDeductions(UUID sellingProductId, BigDecimal orderQuantity);
}

