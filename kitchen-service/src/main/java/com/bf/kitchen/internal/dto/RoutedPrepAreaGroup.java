package com.bf.kitchen.internal.dto;

import java.util.List;
import java.util.UUID;

public record RoutedPrepAreaGroup(
        UUID prepAreaId,
        String areaCode,
        String areaName,
        String printerName,
        String printerIp,
        Integer printerPort,
        UUID kdsDeviceId,
        List<RouteItemDto> items
) {
}
