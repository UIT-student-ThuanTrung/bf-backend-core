package com.bf.order.service.impl;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.OrderFailure;
import com.bf.order.dto.response.OrderHistoryPage;
import com.bf.order.repository.OrderHistoryRepository;
import com.bf.order.security.OrderScope.Role;

import org.springframework.stereotype.Service;

@Service
public class OrderHistoryService {
    private static final int PAGE_SIZE = 25;

    private final OrderHistoryRepository repository;

    public OrderHistoryService(OrderHistoryRepository repository) {
        this.repository = repository;
    }

    public OrderHistoryPage list(int page) {
        var scope = OrderScopeContext.require();
        if (scope.role() != Role.OWNER && scope.role() != Role.MANAGER) {
            throw new OrderFailure(403, "ORDER_HISTORY_FORBIDDEN");
        }
        if (page < 0) {
            throw new OrderFailure(400, "INVALID_ORDER_HISTORY_PAGE");
        }
        var entries = repository.recent(scope.tenantBranch(), PAGE_SIZE + 1, (long) page * PAGE_SIZE);
        return new OrderHistoryPage(
                scope.tenantId(), scope.branchId(), page,
                entries.stream().limit(PAGE_SIZE).toList(), entries.size() > PAGE_SIZE);
    }
}
