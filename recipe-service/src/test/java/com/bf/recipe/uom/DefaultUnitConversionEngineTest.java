package com.bf.recipe.uom;

import com.bf.recipe.uom.exception.IncompatibleUnitException;
import com.bf.recipe.uom.exception.InvalidUnitException;
import com.bf.recipe.uom.impl.DefaultUnitConversionEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Unit Test: UnitConversionEngine - Quy đổi đơn vị đo lường BOM")
class DefaultUnitConversionEngineTest {

    private UnitConversionEngine engine;

    @BeforeEach
    void setUp() {
        engine = new DefaultUnitConversionEngine();
    }

    // ==========================================================
    // 1. NHÓM KHỐI LƯỢNG (MASS)
    // ==========================================================

    @Test
    @DisplayName("MASS-01: Quy đổi kg sang g (1 kg = 1000 g) và tính lượng trừ kho 30g Trà = 0.030 kg")
    void mass_KgToG_ReturnsFactor1000() {
        UnitConversionResult result = engine.calculateConversionFactor("kg", "g");

        assertThat(result.unitFamily()).isEqualTo(UnitFamily.MASS);
        assertThat(result.conversionFactor()).isEqualByComparingTo("1000.0000");

        BigDecimal recipeQuantity = new BigDecimal("30"); // 30g
        BigDecimal stockDeduction = engine.convertToStockQuantity(recipeQuantity, result.conversionFactor());
        assertThat(stockDeduction).isEqualByComparingTo("0.030");
    }

    @Test
    @DisplayName("MASS-02: Quy đổi g sang kg (1 g = 0.001 kg)")
    void mass_GToKg_ReturnsFactor0_001() {
        UnitConversionResult result = engine.calculateConversionFactor("g", "kg");

        assertThat(result.unitFamily()).isEqualTo(UnitFamily.MASS);
        assertThat(result.conversionFactor()).isEqualByComparingTo("0.0010");
    }

    @Test
    @DisplayName("MASS-03: Quy đổi kg sang mg (1 kg = 1,000,000 mg)")
    void mass_KgToMg_ReturnsFactor1Million() {
        UnitConversionResult result = engine.calculateConversionFactor("kg", "mg");

        assertThat(result.unitFamily()).isEqualTo(UnitFamily.MASS);
        assertThat(result.conversionFactor()).isEqualByComparingTo("1000000.0000");
    }

    @Test
    @DisplayName("MASS-04: Cùng đơn vị g sang g (factor = 1.0000)")
    void mass_GToG_ReturnsFactor1() {
        UnitConversionResult result = engine.calculateConversionFactor("g", "g");

        assertThat(result.conversionFactor()).isEqualByComparingTo("1.0000");
    }

    @ParameterizedTest
    @ValueSource(strings = {"KG", "Kg", "kg", "  kilogram  ", "kilo"})
    @DisplayName("MASS-05: Hỗ trợ linh hoạt viết hoa, khoảng trắng và alias của Kilogram")
    void mass_KilogramAliases_NormalizedProperly(String kgAlias) {
        UnitConversionResult result = engine.calculateConversionFactor(kgAlias, "gram");
        assertThat(result.conversionFactor()).isEqualByComparingTo("1000.0000");
    }

    // ==========================================================
    // 2. NHÓM THỂ TÍCH (VOLUME)
    // ==========================================================

    @Test
    @DisplayName("VOLUME-01: Quy đổi lít sang ml (1 lít = 1000 ml) và tính trừ kho 150ml Sữa tươi = 0.150 lít")
    void volume_LiterToMl_ReturnsFactor1000() {
        UnitConversionResult result = engine.calculateConversionFactor("lít", "ml");

        assertThat(result.unitFamily()).isEqualTo(UnitFamily.VOLUME);
        assertThat(result.conversionFactor()).isEqualByComparingTo("1000.0000");

        BigDecimal recipeQuantity = new BigDecimal("150"); // 150ml
        BigDecimal stockDeduction = engine.convertToStockQuantity(recipeQuantity, result.conversionFactor());
        assertThat(stockDeduction).isEqualByComparingTo("0.150");
    }

    @Test
    @DisplayName("VOLUME-02: Quy đổi l sang cl (1 l = 100 cl)")
    void volume_LiterToCl_ReturnsFactor100() {
        UnitConversionResult result = engine.calculateConversionFactor("l", "cl");

        assertThat(result.unitFamily()).isEqualTo(UnitFamily.VOLUME);
        assertThat(result.conversionFactor()).isEqualByComparingTo("100.0000");
    }

    @ParameterizedTest
    @ValueSource(strings = {"L", "lit", "lít", "liter", "litre"})
    @DisplayName("VOLUME-03: Hỗ trợ các biến thể viết Tiếng Việt và Tiếng Anh của Lít")
    void volume_LiterAliases_NormalizedProperly(String literAlias) {
        UnitConversionResult result = engine.calculateConversionFactor(literAlias, "ml");
        assertThat(result.conversionFactor()).isEqualByComparingTo("1000.0000");
    }

    // ==========================================================
    // 3. NHÓM ĐẾM RỜI (COUNT)
    // ==========================================================

    @Test
    @DisplayName("COUNT-01: Cùng đơn vị đếm quả sang quả (factor = 1.0000) trừ kho 4 quả = 4.000 quả")
    void count_SameUnit_ReturnsFactor1() {
        UnitConversionResult result = engine.calculateConversionFactor("quả", "quả");

        assertThat(result.unitFamily()).isEqualTo(UnitFamily.COUNT);
        assertThat(result.conversionFactor()).isEqualByComparingTo("1.0000");

        BigDecimal recipeQuantity = new BigDecimal("4");
        BigDecimal stockDeduction = engine.convertToStockQuantity(recipeQuantity, result.conversionFactor());
        assertThat(stockDeduction).isEqualByComparingTo("4.000");
    }

    @Test
    @DisplayName("COUNT-02: Từ đồng nghĩa quả và trái (cùng nhóm PIECE, factor = 1.0000)")
    void count_Synonyms_ReturnsFactor1() {
        UnitConversionResult result = engine.calculateConversionFactor("trái", "quả");
        assertThat(result.conversionFactor()).isEqualByComparingTo("1.0000");
    }

    @Test
    @DisplayName("COUNT-03: Khác đơn vị đếm rời kèm customFactor (1 hộp = 8 miếng phô mai)")
    void count_DifferentUnitsWithCustomFactor_ReturnsCustomFactor() {
        UnitConversionResult result = engine.calculateConversionFactor("hộp", "miếng", new BigDecimal("8"));

        assertThat(result.unitFamily()).isEqualTo(UnitFamily.COUNT);
        assertThat(result.conversionFactor()).isEqualByComparingTo("8.0000");

        BigDecimal recipeQuantity = new BigDecimal("1"); // 1 miếng
        BigDecimal stockDeduction = engine.convertToStockQuantity(recipeQuantity, result.conversionFactor());
        assertThat(stockDeduction).isEqualByComparingTo("0.125"); // 0.125 hộp
    }

    @Test
    @DisplayName("COUNT-04: Khác đơn vị đếm rời không có customFactor ném IncompatibleUnitException")
    void count_DifferentUnitsWithoutCustomFactor_ThrowsException() {
        assertThatThrownBy(() -> engine.calculateConversionFactor("hộp", "miếng"))
                .isInstanceOf(IncompatibleUnitException.class)
                .hasMessageContaining("cần cung cấp hệ số quy đổi tùy biến");
    }

    // ==========================================================
    // 4. KIỂM THỬ NGOẠI LỆ BẤT TƯƠNG THÍCH (INCOMPATIBLE UNITS)
    // ==========================================================

    @ParameterizedTest
    @CsvSource({
            "kg, ml, Khối lượng sang Thể tích",
            "lít, g, Thể tích sang Khối lượng",
            "kg, quả, Khối lượng sang Đếm rời",
            "ml, lon, Thể tích sang Đếm rời"
    })
    @DisplayName("INCOMPATIBLE-01: Từ chối quy đổi chéo giữa các nhóm đo lường khác nhau")
    void incompatibleUnits_ThrowsIncompatibleUnitException(String stockUnit, String recipeUnit, String scenario) {
        assertThatThrownBy(() -> engine.calculateConversionFactor(stockUnit, recipeUnit))
                .isInstanceOf(IncompatibleUnitException.class)
                .hasMessageContaining("Không thể quy đổi giữa hai nhóm đơn vị khác nhau");
    }

    // ==========================================================
    // 5. KIỂM THỬ ĐƠN VỊ KHÔNG HỢP LỆ (INVALID UNITS)
    // ==========================================================

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    @DisplayName("INVALID-01: Đơn vị null hoặc rỗng ném InvalidUnitException")
    void nullOrBlankUnit_ThrowsInvalidUnitException(String invalidUnit) {
        assertThatThrownBy(() -> engine.calculateConversionFactor(invalidUnit, "g"))
                .isInstanceOf(InvalidUnitException.class);

        assertThatThrownBy(() -> engine.calculateConversionFactor("kg", invalidUnit))
                .isInstanceOf(InvalidUnitException.class);
    }

    @Test
    @DisplayName("INVALID-02: Đơn vị không nhận diện được và không có customFactor ném InvalidUnitException")
    void unknownUnitWithoutCustomFactor_ThrowsInvalidUnitException() {
        assertThatThrownBy(() -> engine.calculateConversionFactor("kg", "xyz_unknown"))
                .isInstanceOf(InvalidUnitException.class)
                .hasMessageContaining("Đơn vị đo lường không được hệ thống hỗ trợ");
    }
}

