package com.bf.kitchen.dto.response;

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
public class PrintTicketResponse {
    private UUID ticketId;
    private UUID orderId;
    private String prepAreaName;
    private String orderType;
    private String queueNo;
    private boolean isReprint;
    private Instant printedAt;
    private String printContent;
    private String escPosBase64;
}
