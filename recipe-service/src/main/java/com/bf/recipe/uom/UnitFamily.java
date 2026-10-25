package com.bf.recipe.uom;

/**
 * Nhóm đại lượng đo lường vật lý.
 * Chỉ cho phép quy đổi tự động giữa các đơn vị trong cùng một nhóm.
 */
public enum UnitFamily {
    MASS,    // Khối lượng (kg, g, mg)
    VOLUME,  // Thể tích (l, ml, cl)
    COUNT    // Đếm rời (quả, trái, cái, lon, gói, hộp, miếng)
}

