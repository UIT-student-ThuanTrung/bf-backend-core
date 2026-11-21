package com.bf.order.service;

import com.bf.order.internal.dto.DraftOrderSummary;
import com.bf.order.internal.dto.DraftOrdersCheckResponse;
import com.bf.order.persistence.OrderDraftRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class OrderDraftService {

    private final OrderDraftRepository draftRepository;

    public DraftOrdersCheckResponse checkDraftItems(UUID tenantId, UUID branchId, UUID productId, UUID variantId) {
        List<DraftOrderSummary> draftOrders = draftRepository.findDraftOrdersByProductOrVariant(
                tenantId, branchId, productId, variantId);

        int totalQuantity = draftOrders.stream().mapToInt(DraftOrderSummary::quantity).sum();
        long uniqueOrdersCount = draftOrders.stream().map(DraftOrderSummary::orderId).distinct().count();

        return new DraftOrdersCheckResponse(
                productId,
                branchId,
                (int) uniqueOrdersCount,
                totalQuantity,
                draftOrders
        );
    }
}
