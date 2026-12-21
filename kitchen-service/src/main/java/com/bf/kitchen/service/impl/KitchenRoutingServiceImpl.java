package com.bf.kitchen.service.impl;

import com.bf.common.security.BranchSecurityResolver;
import com.bf.kitchen.dto.request.RouteItemV2;
import com.bf.kitchen.dto.request.RouteRequestV2;
import com.bf.kitchen.dto.response.RouteResponseV2;
import com.bf.kitchen.dto.response.RouteResultV2;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.internal.dto.RouteItemDto;
import com.bf.kitchen.internal.dto.RouteItemsRequest;
import com.bf.kitchen.internal.dto.RouteItemsResponse;
import com.bf.kitchen.internal.dto.RoutedPrepAreaGroup;
import com.bf.kitchen.service.KitchenRoutingService;
import com.bf.kitchen.service.impl.PrepAreaMappingServiceImpl.RoutingFailure;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class KitchenRoutingServiceImpl implements KitchenRoutingService {

    private final PrepAreaMappingServiceImpl prepAreaMappingService;

    @Override
    public RouteResponseV2 routeV2(UUID branchId, RouteRequestV2 request) {
        if (request.items() == null || request.items().isEmpty()) {
            throw new RoutingFailure("ROUTING_NOT_CONFIGURED");
        }

        Set<UUID> keys = new HashSet<>();
        List<RouteResultV2> results = new ArrayList<>();
        for (RouteItemV2 item : request.items()) {
            if (item == null || item.itemKey() == null || !keys.add(item.itemKey())
                    || item.productId() == null || item.categoryId() == null) {
                throw new RoutingFailure("ROUTING_AMBIGUOUS");
            }
            var route = prepAreaMappingService.resolveRoute(branchId, item.productId(), item.categoryId());
            results.add(new RouteResultV2(
                    item.itemKey(), item.productId(), item.categoryId(), route.area().getId(), route.matchedBy(),
                    route.area().getServiceMode()));
        }
        return new RouteResponseV2(2, request.requestId(), request.tenantId(), request.branchId(), List.copyOf(results));
    }

    @Override
    public RouteItemsResponse routeItems(UUID branchId, RouteItemsRequest request) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        Map<PrepArea, List<RouteItemDto>> groupedItems = new LinkedHashMap<>();

        for (RouteItemDto item : request.items()) {
            PrepArea area = prepAreaMappingService.resolvePrepArea(effectiveBranchId, item.productId(), item.categoryId());
            groupedItems.computeIfAbsent(area, key -> new ArrayList<>()).add(item);
        }

        List<RoutedPrepAreaGroup> groups = groupedItems.entrySet().stream()
                .map(entry -> {
                    PrepArea area = entry.getKey();
                    return new RoutedPrepAreaGroup(
                            area.getId(),
                            area.getAreaCode(),
                            area.getAreaName(),
                            area.getPrinterName(),
                            area.getPrinterIp(),
                            area.getPrinterPort(),
                            area.getKdsDeviceId(),
                            entry.getValue());
                })
                .toList();

        log.info("[INTERNAL ROUTING] Routed {} item(s) into {} prep area group(s) for branch {}",
                request.items().size(), groups.size(), effectiveBranchId);
        return new RouteItemsResponse(groups);
    }
}
