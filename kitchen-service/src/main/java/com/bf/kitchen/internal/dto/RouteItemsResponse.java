package com.bf.kitchen.internal.dto;

import java.util.List;

public record RouteItemsResponse(
        List<RoutedPrepAreaGroup> groups
) {
}
