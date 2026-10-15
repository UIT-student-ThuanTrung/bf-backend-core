package com.bf.recipe.uom.impl;

import com.bf.recipe.uom.StandardUnit;
import com.bf.recipe.uom.UnitConversionEngine;
import com.bf.recipe.uom.UnitConversionResult;
import com.bf.recipe.uom.UnitFamily;
import com.bf.recipe.uom.exception.IncompatibleUnitException;
import com.bf.recipe.uom.exception.InvalidUnitException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

/**
 * Cài đặt mặc định của UnitConversionEngine.
 * Xử lý chuẩn hoá đơn vị, đối chiếu nhóm vật lý và tính toán hệ số quy đổi với scale = 4.
 */
@Service
@Slf4j
public class DefaultUnitConversionEngine implements UnitConversionEngine {

    public static final int FACTOR_SCALE = 4;
    public static final int STOCK_QUANTITY_SCALE = 3;

    @Override
    public UnitConversionResult calculateConversionFactor(String stockUnit, String recipeUnit) {
        return calculateConversionFactor(stockUnit, recipeUnit, null);
    }

    @Override
    public UnitConversionResult calculateConversionFactor(String stockUnit, String recipeUnit, BigDecimal customFactor) {
        if (stockUnit == null || stockUnit.isBlank()) {
            throw new InvalidUnitException("Đơn vị lưu kho (stockUnit) không được để trống.");
        }
        if (recipeUnit == null || recipeUnit.isBlank()) {
            throw new InvalidUnitException("Đơn vị tiêu hao công thức (recipeUnit) không được để trống.");
        }

        String trimmedStock = stockUnit.trim();
        String trimmedRecipe = recipeUnit.trim();

        // 1. Trường hợp hai đơn vị giống nhau hoàn toàn theo chuỗi
        if (trimmedStock.equalsIgnoreCase(trimmedRecipe)) {
            BigDecimal factor = (customFactor != null && customFactor.compareTo(BigDecimal.ZERO) > 0)
                    ? customFactor.setScale(FACTOR_SCALE, RoundingMode.HALF_UP)
                    : BigDecimal.ONE.setScale(FACTOR_SCALE, RoundingMode.HALF_UP);

            UnitFamily family = StandardUnit.fromString(trimmedStock)
                    .map(StandardUnit::getFamily)
                    .orElse(UnitFamily.COUNT);

            return new UnitConversionResult(trimmedStock, trimmedRecipe, family, factor);
        }

        // 2. Tra cứu danh mục StandardUnit
        Optional<StandardUnit> stockOpt = StandardUnit.fromString(trimmedStock);
        Optional<StandardUnit> recipeOpt = StandardUnit.fromString(trimmedRecipe);

        // Nếu một trong hai đơn vị không nằm trong từ điển chuẩn
        if (stockOpt.isEmpty() || recipeOpt.isEmpty()) {
            if (customFactor != null && customFactor.compareTo(BigDecimal.ZERO) > 0) {
                log.info("Sử dụng customFactor {} cho đơn vị chưa chuẩn hoá: {} -> {}", customFactor, trimmedStock, trimmedRecipe);
                return new UnitConversionResult(trimmedStock, trimmedRecipe, UnitFamily.COUNT,
                        customFactor.setScale(FACTOR_SCALE, RoundingMode.HALF_UP));
            }
            String unsupported = stockOpt.isEmpty() ? trimmedStock : trimmedRecipe;
            throw new InvalidUnitException("Đơn vị đo lường không được hệ thống hỗ trợ: '" + unsupported +
                    "'. Vui lòng kiểm tra lại đơn vị hoặc cung cấp hệ số quy đổi hợp lệ.");
        }

        StandardUnit stockStandard = stockOpt.get();
        StandardUnit recipeStandard = recipeOpt.get();

        // 3. Kiểm tra tính tương thích nhóm đo lường (Dimension Compatibility)
        if (stockStandard.getFamily() != recipeStandard.getFamily()) {
            throw new IncompatibleUnitException(String.format(
                    "Không thể quy đổi giữa hai nhóm đơn vị khác nhau: '%s' (%s) và '%s' (%s).",
                    trimmedStock, stockStandard.getFamily(),
                    trimmedRecipe, recipeStandard.getFamily()
            ));
        }

        UnitFamily family = stockStandard.getFamily();

        // 4. Tính toán hệ số quy đổi
        BigDecimal factor;
        if (family == UnitFamily.MASS || family == UnitFamily.VOLUME) {
            // factor = factorToBase(stock) / factorToBase(recipe)
            // Ví dụ: kg (1.0) -> g (0.001) => 1.0 / 0.001 = 1000.0000
            factor = stockStandard.getFactorToBase()
                    .divide(recipeStandard.getFactorToBase(), FACTOR_SCALE, RoundingMode.HALF_UP);
        } else {
            // Nhóm COUNT: Nếu cùng đại diện (vd: quả vs trái)
            if (stockStandard == recipeStandard) {
                factor = BigDecimal.ONE.setScale(FACTOR_SCALE, RoundingMode.HALF_UP);
            } else if (customFactor != null && customFactor.compareTo(BigDecimal.ZERO) > 0) {
                factor = customFactor.setScale(FACTOR_SCALE, RoundingMode.HALF_UP);
            } else {
                throw new IncompatibleUnitException(String.format(
                        "Đơn vị đếm rời '%s' và '%s' cần cung cấp hệ số quy đổi tùy biến (custom conversion factor > 0).",
                        trimmedStock, trimmedRecipe
                ));
            }
        }

        return new UnitConversionResult(trimmedStock, trimmedRecipe, family, factor);
    }

    @Override
    public BigDecimal convertToStockQuantity(BigDecimal recipeQuantity, BigDecimal conversionFactor) {
        if (recipeQuantity == null) {
            throw new IllegalArgumentException("Số lượng công thức không được null.");
        }
        if (conversionFactor == null || conversionFactor.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Hệ số quy đổi conversionFactor phải lớn hơn 0.");
        }

        return recipeQuantity.divide(conversionFactor, STOCK_QUANTITY_SCALE, RoundingMode.HALF_UP);
    }
}

