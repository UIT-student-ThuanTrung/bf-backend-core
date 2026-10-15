package com.bf.catalog.dto.options;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

@Schema(description = "Cấu hình toàn bộ tùy chọn (Size, Đường, Đá, Topping, Ghi chú) lưu dưới dạng JSONB")
public record OptionsConfig(
    @Schema(description = "Danh sách kích cỡ hỗ trợ")
    List<SizeOption> sizes,

    @Schema(description = "Danh sách mức đường cho phép")
    List<SugarOption> sugarLevels,

    @Schema(description = "Danh sách mức đá cho phép")
    List<IceOption> iceLevels,

    @Schema(description = "Danh sách Topping được phép chọn kèm")
    List<ToppingReference> toppings,

    @Schema(description = "Danh sách ghi chú nhanh (1-chạm) trên POS")
    List<String> presetNotes,

    @Schema(description = "Cho phép thu ngân nhập ghi chú tự do trên POS", example = "true")
    boolean allowCustomNote
) {
    public OptionsConfig {
        if (sizes == null) sizes = List.of();
        if (sugarLevels == null) sugarLevels = List.of();
        if (iceLevels == null) iceLevels = List.of();
        if (toppings == null) toppings = List.of();
        if (presetNotes == null) presetNotes = List.of();
    }
}
