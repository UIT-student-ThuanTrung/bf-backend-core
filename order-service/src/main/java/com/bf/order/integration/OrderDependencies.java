package com.bf.order.integration;

import com.bf.order.api.OrderApi.ItemInput;
import com.bf.order.domain.Order;
import com.bf.order.domain.RecipeReferenceSet;
import java.util.*;

/** Required owner APIs, never production test doubles. Missing contracts fail closed. */
public interface OrderDependencies {
    default com.bf.order.domain.TakeawayPolicy takeawayPolicy() {
        throw new com.bf.order.domain.OrderFailure(503, "DEPENDENCY_NOT_CONFIGURED");
    }
    Order.OpenShift verifyShift(UUID shiftId);
    void verifyTable(UUID tableId);
    Order.Quote quote(ItemInput input);
    RecipeReferenceSet references(Order.Item item);
    /**
     * Resolves branch-specific prepAreaId per orderItemId via kitchen-service US-39 routing.
     * Returning an empty map falls back to each item's quote prepAreaId.
     */
    default Map<UUID, UUID> resolvePrepAreas(List<Order.Item> items) {
        return Map.of();
    }
    void deliver(String target, String storedPayload);
}
