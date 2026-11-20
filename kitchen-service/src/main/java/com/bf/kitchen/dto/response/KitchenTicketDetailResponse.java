package com.bf.kitchen.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class KitchenTicketDetailResponse {
    private UUID ticketId;
    private UUID orderId;
    private UUID batchId;
    private UUID prepAreaId;
    private String orderType;
    private String queueNo;
    private LocalDate businessDate;
    private String status;
    private Instant createdAt;
    private Instant updatedAt;
    private Instant printedAt;
    private long elapsedMinutes;

    @Builder.Default
    private List<ItemDto> items = new ArrayList<>();

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ItemDto {
        private UUID id;
        private UUID partId;
        private UUID orderItemId;
        private int quantity;
        private String itemName;
        private String status;
        private String note;
        private Instant createdAt;
    }
}
