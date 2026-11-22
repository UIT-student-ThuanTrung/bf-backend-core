package com.bf.kitchen.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Thông tin trạng thái khả dụng món ăn trên màn hình KDS")
public class DishAvailabilityResponse {

    @Schema(description = "ID món ăn")
    private UUID productId;

    @Schema(description = "Mã món ăn")
    private String productCode;

    @Schema(description = "Tên món ăn")
    private String productName;

    @Schema(description = "ID chi nhánh")
    private UUID branchId;

    @Schema(description = "Trạng thái khả dụng (true = sẵn sàng, false = tạm ngưng)")
    private boolean isAvailable;

    @Schema(description = "Lý do tạm ngưng")
    private String unavailableReason;

    @Schema(description = "Chi tiết lý do")
    private String reasonDetail;

    @Schema(description = "Thời điểm mở lại dự kiến")
    private Instant availableAgainAt;

    @Schema(description = "ID nhân viên thực hiện cập nhật")
    private UUID updatedBy;

    @Schema(description = "Thời điểm cập nhật")
    private Instant updatedAt;

    @Schema(description = "Số lượng đơn hàng nháp đang chứa món này chưa gửi bếp")
    private int affectedDraftOrdersCount;

    @Builder.Default
    @Schema(description = "Danh sách chi tiết các đơn nháp bị ảnh hưởng")
    private List<DraftOrderSummaryDto> affectedDraftOrders = Collections.emptyList();

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Tóm tắt đơn hàng nháp")
    public static class DraftOrderSummaryDto {
        private UUID orderId;
        private UUID tableId;
        private String tableLabel;
        private int quantity;
        private UUID createdBy;
    }
}
