package com.bf.kitchen.push;

import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import com.bf.kitchen.entity.enums.KitchenOrderType;
import com.bf.kitchen.repository.KitchenTicketItemRepository;
import com.bf.kitchen.security.KitchenScopeGuard;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class WaiterSubscriptionService {
    private final KitchenScopeGuard guard;
    private final KitchenTicketItemRepository items;
    private final WaiterPush push;

    public record Watch(@NotNull UUID itemId, @NotNull UUID tableId) {}

    public record Subscription(
            @NotNull @Size(max = 2048) String endpoint,
            @NotNull @Size(max = 200) List<@NotNull @Valid Watch> watches) {}

    public record PushConfiguration(boolean enabled, String applicationServerKey) {}

    public PushConfiguration configuration() {
        guard.actor(TenantContextHolder.requireBranchId(), "WAITER");
        return new PushConfiguration(push.enabled(), push.publicKey());
    }

    @Transactional(readOnly = true)
    public int subscribe(Subscription request) {
        UUID tenant = TenantContextHolder.requireTenantId();
        UUID branch = TenantContextHolder.requireBranchId();
        UUID actor = guard.actor(branch, "WAITER");
        var endpoint = push.validate(request.endpoint());
        var pending = new HashMap<UUID, UUID>();
        for (Watch watch : request.watches()) {
            var item = items.findByIdAndTenantIdAndBranchId(watch.itemId(), tenant, branch)
                    .orElseThrow(() -> {
                        log.warn("Waiter subscription item unavailable for tenant={} branch={} actor={}",
                                tenant, branch, actor);
                        return new ResourceNotFoundException("Kitchen item not found");
                    });
            guard.item(branch, item);
            var ticket = item.getTicket();
            UUID table = item.getServingTableId() == null ? ticket.getTableId() : item.getServingTableId();
            if (ticket.getOrderType() == KitchenOrderType.DINE_IN && watch.tableId().equals(table)
                    && (item.getStatus() == KitchenItemStatus.QUEUED
                            || item.getStatus() == KitchenItemStatus.IN_PROGRESS)) {
                pending.put(item.getId(), table);
            }
        }
        push.replace(endpoint, tenant, branch, actor, pending);
        return pending.size();
    }
}
