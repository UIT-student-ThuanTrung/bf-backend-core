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
public class KdsStationHealthResponse {
    private UUID prepAreaId;
    private String prepAreaName;
    private boolean online;
    private int activeDeviceCount;
    private Instant lastHeartbeatAt;
    private boolean fallbackPrintRecommended;
}
