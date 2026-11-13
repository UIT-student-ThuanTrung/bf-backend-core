package com.bf.kitchen.internal.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.UnauthorizedException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.internal.dto.RouteItemDto;
import com.bf.kitchen.internal.dto.RouteItemsRequest;
import com.bf.kitchen.internal.dto.RouteItemsResponse;
import com.bf.kitchen.internal.dto.RoutedPrepAreaGroup;
import com.bf.kitchen.service.PrepAreaMappingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/internal/v1/kitchen")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Internal Kitchen Routing", description = "Internal APIs for order-service to route ordered items to designated prep areas (US-39, US-10)")
public class InternalPrepRoutingController {

    private final PrepAreaMappingService prepAreaMappingService;

    @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}")
    private String expectedInternalSecret;

    @Operation(summary = "Route order items to prep areas (Internal)",
            description = "Called by order-service to resolve prep areas (Kitchen, Bar, etc.) for each line item upon placing an order.")
    @PostMapping(value = "/route-items", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<RouteItemsResponse>> routeItems(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody RouteItemsRequest request) {

        if (expectedInternalSecret != null && !expectedInternalSecret.isBlank()
                && !expectedInternalSecret.equals(internalSecret)) {
            log.warn("[SECURITY ALERT] Rejecting unauthorized internal route items request");
            throw new UnauthorizedException("Unauthorized: Missing or invalid internal gateway/service secret");
        }

        UUID effectiveBranchId = resolveBranchId(branchId);

        // Group items by resolved PrepArea
        Map<PrepArea, List<RouteItemDto>> groupedItems = new LinkedHashMap<>();

        for (RouteItemDto item : request.items()) {
            PrepArea area = prepAreaMappingService.resolvePrepArea(effectiveBranchId, item.productId(), item.categoryId());
            groupedItems.computeIfAbsent(area, k -> new ArrayList<>()).add(item);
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
                            entry.getValue()
                    );
                })
                .toList();

        log.info("[INTERNAL ROUTING] Routed {} item(s) into {} prep area group(s) for branch {}",
                request.items().size(), groups.size(), effectiveBranchId);

        return ResponseEntity.ok(ApiResponse.success(new RouteItemsResponse(groups), "Items routed to prep areas successfully"));
    }

    private UUID resolveBranchId(UUID branchId) {
        if (branchId != null) {
            return branchId;
        }
        UUID contextBranchId = TenantContextHolder.getBranchId();
        if (contextBranchId != null) {
            return contextBranchId;
        }
        throw new BadRequestException("Missing branch information (branchId or X-Branch-Id header)");
    }
}
