package com.bf.kitchen.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class KdsStationSyncResponse {
    private UUID prepAreaId;
    private String prepAreaName;
    private boolean kdsOnline;
    private Instant serverTimestamp;
    private Long latestSequenceNo;
    private int totalActiveTickets;

    @Builder.Default
    private List<KitchenTicketResponse> activeTickets = new ArrayList<>();
}
