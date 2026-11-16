package com.bf.kitchen.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class KitchenMetricsSummary {

    private long totalQueuedTickets;
    private long totalInProgressTickets;
    private long totalReadyTickets;
    private long totalOverdueTickets;
    private double averagePrepTimeSeconds;
}
