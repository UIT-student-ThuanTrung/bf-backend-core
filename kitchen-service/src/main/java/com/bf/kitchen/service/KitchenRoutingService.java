package com.bf.kitchen.service;

import com.bf.kitchen.dto.request.RouteRequestV2;
import com.bf.kitchen.dto.response.RouteResponseV2;
import com.bf.kitchen.internal.dto.RouteItemsRequest;
import com.bf.kitchen.internal.dto.RouteItemsResponse;

import java.util.UUID;

public interface KitchenRoutingService {

    RouteResponseV2 routeV2(UUID branchId, RouteRequestV2 request);

    RouteItemsResponse routeItems(UUID branchId, RouteItemsRequest request);
}
