package com.bf.recipe.uom;

import java.math.BigDecimal;

/**
 * Kết quả tính toán hệ số quy đổi đơn vị giữa đơn vị kho và đơn vị công thức.
 *
 * @param stockUnit        Đơn vị gốc trong kho (vd: kg, lít, hộp)
 * @param recipeUnit       Đơn vị tiêu hao công thức (vd: g, ml, miếng)
 * @param unitFamily       Nhóm đo lường (MASS, VOLUME, COUNT)
 * @param conversionFactor Hệ số quy đổi (1 đơn vị kho = conversionFactor đơn vị công thức)
 */
public record UnitConversionResult(
        String stockUnit,
        String recipeUnit,
        UnitFamily unitFamily,
        BigDecimal conversionFactor
) {
}

