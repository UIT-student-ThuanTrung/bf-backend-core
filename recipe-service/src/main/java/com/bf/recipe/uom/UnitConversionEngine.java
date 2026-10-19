package com.bf.recipe.uom;

import java.math.BigDecimal;

/**
 * Engine quy đổi đơn vị đo lường giữa đơn vị lưu kho và đơn vị công thức.
 */
public interface UnitConversionEngine {

    /**
     * Tính toán hệ số quy đổi giữa đơn vị lưu kho và đơn vị công thức.
     *
     * @param stockUnit  Đơn vị lưu kho của nguyên liệu (vd: kg, lít)
     * @param recipeUnit Đơn vị định lượng trong công thức (vd: g, ml, quả)
     * @return UnitConversionResult chứa hệ số quy đổi chuẩn (scale 4)
     */
    UnitConversionResult calculateConversionFactor(String stockUnit, String recipeUnit);

    /**
     * Tính toán hệ số quy đổi với hệ số tuỳ biến do người dùng khai báo (hữu ích cho nhóm COUNT như 1 hộp = 8 miếng).
     *
     * @param stockUnit    Đơn vị lưu kho của nguyên liệu
     * @param recipeUnit   Đơn vị định lượng trong công thức
     * @param customFactor Hệ số tuỳ biến (nếu có)
     * @return UnitConversionResult
     */
    UnitConversionResult calculateConversionFactor(String stockUnit, String recipeUnit, BigDecimal customFactor);

    /**
     * Quy đổi số lượng tiêu hao công thức sang số lượng thực tế cần trừ trong kho.
     * Công thức: stockQuantity = recipeQuantity / conversionFactor
     *
     * @param recipeQuantity   Số lượng tiêu hao công thức (vd: 30g)
     * @param conversionFactor Hệ số quy đổi (vd: 1000.0000)
     * @return Số lượng trừ kho theo đơn vị kho (vd: 0.030 kg)
     */
    BigDecimal convertToStockQuantity(BigDecimal recipeQuantity, BigDecimal conversionFactor);
}

