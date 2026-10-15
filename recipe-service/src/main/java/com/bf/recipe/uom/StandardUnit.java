package com.bf.recipe.uom;

import lombok.Getter;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Danh mục đơn vị đo lường chuẩn hoá và tỷ lệ so với đơn vị cơ sở (Base Unit) của từng nhóm.
 */
@Getter
public enum StandardUnit {

    // --- Nhóm Khối Lượng (MASS) - Đơn vị gốc: KG ---
    KILOGRAM(UnitFamily.MASS, "kg", new BigDecimal("1.0"),
            List.of("kg", "kilogram", "kilo", "kgm")),
    GRAM(UnitFamily.MASS, "g", new BigDecimal("0.001"),
            List.of("g", "gram", "gr", "gm")),
    MILLIGRAM(UnitFamily.MASS, "mg", new BigDecimal("0.000001"),
            List.of("mg", "milligram")),

    // --- Nhóm Thể Tích (VOLUME) - Đơn vị gốc: L ---
    LITER(UnitFamily.VOLUME, "l", new BigDecimal("1.0"),
            List.of("l", "lit", "lít", "liter", "litre")),
    MILLILITER(UnitFamily.VOLUME, "ml", new BigDecimal("0.001"),
            List.of("ml", "mililit", "milliliter", "mlt")),
    CENTILITER(UnitFamily.VOLUME, "cl", new BigDecimal("0.01"),
            List.of("cl", "centilit", "centiliter")),

    // --- Nhóm Đếm Rời (COUNT) - Đơn vị gốc: 1.0 ---
    PIECE(UnitFamily.COUNT, "quả", new BigDecimal("1.0"),
            List.of("qua", "quả", "trai", "trái", "cai", "cái", "chiec", "chiếc")),
    CAN(UnitFamily.COUNT, "lon", new BigDecimal("1.0"),
            List.of("lon")),
    BOTTLE(UnitFamily.COUNT, "chai", new BigDecimal("1.0"),
            List.of("chai")),
    PACK(UnitFamily.COUNT, "gói", new BigDecimal("1.0"),
            List.of("goi", "gói", "bich", "bịch", "túi", "tui")),
    BOX(UnitFamily.COUNT, "hộp", new BigDecimal("1.0"),
            List.of("hop", "hộp", "thung", "thùng")),
    SLICE(UnitFamily.COUNT, "miếng", new BigDecimal("1.0"),
            List.of("mieng", "miếng", "lat", "lát")),
    CUP(UnitFamily.COUNT, "ly", new BigDecimal("1.0"),
            List.of("ly", "coc", "cốc", "phan", "phần"));

    private final UnitFamily family;
    private final String baseSymbol;
    private final BigDecimal factorToBase;
    private final List<String> aliases;

    StandardUnit(UnitFamily family, String baseSymbol, BigDecimal factorToBase, List<String> aliases) {
        this.family = family;
        this.baseSymbol = baseSymbol;
        this.factorToBase = factorToBase;
        this.aliases = aliases;
    }

    private static final Map<String, StandardUnit> ALIAS_MAP = new HashMap<>();

    static {
        for (StandardUnit unit : values()) {
            for (String alias : unit.aliases) {
                ALIAS_MAP.put(alias.toLowerCase(), unit);
            }
            ALIAS_MAP.put(unit.baseSymbol.toLowerCase(), unit);
            ALIAS_MAP.put(unit.name().toLowerCase(), unit);
        }
    }

    /**
     * Tra cứu StandardUnit từ chuỗi ký tự bất kỳ (không phân biệt hoa thường, khoảng trắng).
     */
    public static Optional<StandardUnit> fromString(String rawUnit) {
        if (rawUnit == null || rawUnit.isBlank()) {
            return Optional.empty();
        }
        String normalized = rawUnit.trim().toLowerCase();
        return Optional.ofNullable(ALIAS_MAP.get(normalized));
    }
}

