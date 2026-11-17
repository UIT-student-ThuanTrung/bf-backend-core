package com.bf.kitchen.client;

import com.bf.kitchen.client.dto.DraftOrdersCheckClientResponse;

import java.util.Optional;
import java.util.UUID;

public interface OrderIntegrationClient {

    Optional<DraftOrdersCheckClientResponse> checkDraftOrders(UUID productId, UUID branchId);
}
