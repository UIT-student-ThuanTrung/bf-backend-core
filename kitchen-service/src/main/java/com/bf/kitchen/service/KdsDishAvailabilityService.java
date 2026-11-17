package com.bf.kitchen.service;

import com.bf.kitchen.dto.request.MarkDishOutOfStockRequest;
import com.bf.kitchen.dto.response.DishAvailabilityResponse;
import com.bf.kitchen.dto.response.PrepAreaDishStatusResponse;

import java.util.List;
import java.util.UUID;

public interface KdsDishAvailabilityService {

    DishAvailabilityResponse markDishOutOfStock(
            UUID branchId, UUID productId, MarkDishOutOfStockRequest request, UUID actorId, String actorName);

    DishAvailabilityResponse resumeDish(
            UUID branchId, UUID productId, UUID actorId, String actorName);

    List<PrepAreaDishStatusResponse> getDishesStatusByPrepArea(
            UUID branchId, UUID prepAreaId);

    DishAvailabilityResponse getDishAvailability(
            UUID branchId, UUID productId);
}
