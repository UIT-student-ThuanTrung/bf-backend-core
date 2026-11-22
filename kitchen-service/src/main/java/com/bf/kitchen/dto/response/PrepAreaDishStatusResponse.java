package com.bf.kitchen.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Trạng thái phục vụ của món ăn theo khu vực chế biến KDS")
public class PrepAreaDishStatusResponse {

    @Schema(description = "ID món ăn")
    private UUID productId;

    @Schema(description = "Mã món ăn")
    private String productCode;

    @Schema(description = "Tên món ăn")
    private String productName;

    @Schema(description = "ID khu vực chế biến")
    private UUID prepAreaId;

    @Schema(description = "Tên khu vực chế biến")
    private String prepAreaName;

    @Schema(description = "Trạng thái phục vụ (true = đang bán, false = tạm hết)")
    private boolean isAvailable;

    @Schema(description = "Lý do tạm hết")
    private String unavailableReason;

    @Schema(description = "Chi tiết lý do")
    private String reasonDetail;

    @Schema(description = "Thời điểm mở lại dự kiến")
    private Instant availableAgainAt;
}
