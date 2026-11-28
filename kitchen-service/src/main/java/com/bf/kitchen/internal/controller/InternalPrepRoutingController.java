package com.bf.kitchen.internal.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.UnauthorizedException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.BranchSecurityResolver;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.security.OrderRoutingSecurityConfig;
import com.bf.kitchen.service.impl.PrepAreaMappingServiceImpl.RoutingFailure;
import com.bf.kitchen.internal.dto.RouteItemDto;
import com.bf.kitchen.internal.dto.RouteItemsRequest;
import com.bf.kitchen.internal.dto.RouteItemsResponse;
import com.bf.kitchen.internal.dto.RoutedPrepAreaGroup;
import com.bf.kitchen.service.impl.PrepAreaMappingServiceImpl;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestBody;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/internal")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Internal Kitchen Routing", description = "Internal APIs for order-service to route ordered items to designated prep areas (US-39, US-10)")
public class InternalPrepRoutingController {

    private final PrepAreaMappingServiceImpl prepAreaMappingService;

    public record RouteItemV2(UUID itemKey, UUID productId, UUID categoryId) {}
    public record RouteRequestV2(int schemaVersion, UUID requestId, UUID tenantId, UUID branchId, List<RouteItemV2> items) {}
    public record RouteResultV2(UUID itemKey, UUID productId, UUID categoryId, UUID prepAreaId, String matchedBy) {}
    public record RouteResponseV2(int schemaVersion, UUID requestId, UUID tenantId, UUID branchId, List<RouteResultV2> items) {}

    @PostMapping(value="/v2/kitchen/route-items", consumes=MediaType.APPLICATION_JSON_VALUE, produces=MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Resolve scoped PRODUCT/CATEGORY/configured DEFAULT routes", security = @SecurityRequirement(name = "orderRoutingService"))
    @Parameter(name = "X-Tenant-Id", in = ParameterIn.HEADER, required = true, description = "Canonical UUID in the provisioned grant; must match body scope.")
    @Parameter(name = "X-Branch-Id", in = ParameterIn.HEADER, required = true, description = "Canonical UUID in the provisioned tenant/branch grant.")
    public ResponseEntity<ApiResponse<RouteResponseV2>> routeV2(@RequestBody RouteRequestV2 request) {
        var principal = OrderRoutingSecurityConfig.require("KITCHEN_ROUTE_RESOLVE");
        if (request.schemaVersion() != 2 || request.requestId() == null || !principal.tenantId().equals(request.tenantId())
                || !principal.branchId().equals(request.branchId())) throw new RoutingFailure("SERVICE_SCOPE_FORBIDDEN");
        if (request.items() == null || request.items().isEmpty()) throw new RoutingFailure("ROUTING_NOT_CONFIGURED");
        var keys = new HashSet<UUID>();
        var results = new ArrayList<RouteResultV2>();
        for (var item : request.items()) {
            if (item == null || item.itemKey() == null || !keys.add(item.itemKey()) || item.productId() == null || item.categoryId() == null) {
                throw new RoutingFailure("ROUTING_AMBIGUOUS");
            }
            var route = prepAreaMappingService.resolveRoute(principal.branchId(), item.productId(), item.categoryId());
            results.add(new RouteResultV2(item.itemKey(), item.productId(), item.categoryId(), route.area().getId(), route.matchedBy()));
        }
        return ResponseEntity.ok(ApiResponse.success(new RouteResponseV2(2, request.requestId(), request.tenantId(), request.branchId(), List.copyOf(results))));
    }

    @ExceptionHandler(RoutingFailure.class)
    ResponseEntity<ApiResponse<Void>> routeFailure(RoutingFailure failure) {
        int status = "SERVICE_SCOPE_FORBIDDEN".equals(failure.getMessage()) ? 403 : 409;
        return ResponseEntity.status(status).body(ApiResponse.error(status, "Routing rejected", Map.of("errorCode", failure.getMessage())));
    }

    @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}")
    private String expectedInternalSecret;

    @Value("${kitchen.order-secret:kitchen-internal-secret}")
    private String orderSecret;

    @Hidden
    @Operation(summary = "Route order items to prep areas (Internal)",
            description = "Called by order-service to resolve prep areas (Kitchen, Bar, etc.) for each line item upon placing an order.")
    @PostMapping(value = {"/v1/kitchen/route-items", "/route-items"}, consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<RouteItemsResponse>> routeItems(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantIdHeader,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody RouteItemsRequest request) {

        if (!isAuthorizedSecret(internalSecret)) {
            log.warn("[SECURITY ALERT] Rejecting unauthorized internal route items request");
            throw new UnauthorizedException("Unauthorized: Missing or invalid internal gateway/service secret");
        }

        if (tenantIdHeader != null && !TenantContextHolder.hasTenantId()) {
            TenantContextHolder.setTenantId(tenantIdHeader);
        }

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);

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

    private boolean isAuthorizedSecret(String supplied) {
        if ((expectedInternalSecret == null || expectedInternalSecret.isBlank())
                && (orderSecret == null || orderSecret.isBlank())) {
            return true;
        }
        if (supplied == null || supplied.isBlank()) {
            return false;
        }
        byte[] suppliedBytes = supplied.getBytes(StandardCharsets.UTF_8);
        boolean matchesInternal = expectedInternalSecret != null && !expectedInternalSecret.isBlank()
                && MessageDigest.isEqual(expectedInternalSecret.getBytes(StandardCharsets.UTF_8), suppliedBytes);
        boolean matchesOrder = orderSecret != null && !orderSecret.isBlank()
                && MessageDigest.isEqual(orderSecret.getBytes(StandardCharsets.UTF_8), suppliedBytes);
        return matchesInternal || matchesOrder;
    }
}
