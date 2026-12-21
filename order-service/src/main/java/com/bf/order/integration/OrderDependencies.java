package com.bf.order.integration;

import com.bf.order.api.OrderApi.ItemInput;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;
import com.bf.order.domain.RecipeReferenceSet;
import com.bf.order.domain.SentItemChange;
import com.bf.order.domain.TakeawayPolicy;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Required owner APIs, never production test doubles. Missing contracts fail closed. */
public interface OrderDependencies {
    default TakeawayPolicy takeawayPolicy() {
        throw new OrderFailure(503, "DEPENDENCY_NOT_CONFIGURED");
    }

    default List<SentItemChange.Fact> preparation(UUID itemId) {
        throw new OrderFailure(503, "PREPARATION_UNVERIFIED");
    }

    Order.OpenShift verifyShift(UUID shiftId);

    default UUID currentPos() {
        throw new OrderFailure(503, "POS_NOT_CONFIGURED");
    }

    void verifyTable(UUID tableId);

    default String kitchenTableName(UUID id) {
        return null; // Older Table providers have no display name.
    }

    default String transferTableName(UUID tableId, boolean vacant) {
        throw new OrderFailure(503, "TABLE_NAME_UNAVAILABLE");
    }

    default Order.Quote quoteForSend(ItemInput input, Map<UUID, String> modes) {
        return quote(input);
    }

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
