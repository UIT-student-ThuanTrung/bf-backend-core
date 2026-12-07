package com.bf.kitchen.internal.controller;

import com.bf.kitchen.dto.request.RouteRequestV2;
import com.bf.kitchen.dto.response.RouteResponseV2;
import com.bf.kitchen.service.KitchenRoutingService;
import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.UnauthorizedException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.security.OrderRoutingSecurityConfig;
import com.bf.kitchen.service.impl.PrepAreaMappingServiceImpl.RoutingFailure;
import com.bf.kitchen.internal.dto.RouteItemsRequest;
import com.bf.kitchen.internal.dto.RouteItemsResponse;
import com.bf.kitchen.security.KitchenLegacySecretVerifier;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/internal")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Internal Kitchen Routing", description = "Routes Order Service items to prep areas")
public class InternalPrepRoutingController {

    private final KitchenRoutingService routingService;

    private final KitchenLegacySecretVerifier secretVerifier;

    @PostMapping(value = "/v2/kitchen/route-items",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Resolve scoped PRODUCT/CATEGORY/configured DEFAULT routes",
            security = @SecurityRequirement(name = "orderRoutingService"))
    @Parameter(name = "X-Tenant-Id", in = ParameterIn.HEADER, required = true,
            description = "Canonical UUID in the provisioned grant; must match body scope.")
    @Parameter(name = "X-Branch-Id", in = ParameterIn.HEADER, required = true,
            description = "Canonical UUID in the provisioned tenant/branch grant.")
    public ResponseEntity<ApiResponse<RouteResponseV2>> routeV2(@RequestBody RouteRequestV2 request) {
        var principal = OrderRoutingSecurityConfig.require("KITCHEN_ROUTE_RESOLVE");
        if (request.schemaVersion() != 2 || request.requestId() == null
                || !principal.tenantId().equals(request.tenantId())
                || !principal.branchId().equals(request.branchId())) {
            throw new RoutingFailure("SERVICE_SCOPE_FORBIDDEN");
        }
        return ResponseEntity.ok(ApiResponse.success(routingService.routeV2(principal.branchId(), request)));
    }

    @ExceptionHandler(RoutingFailure.class)
    ResponseEntity<ApiResponse<Void>> routeFailure(RoutingFailure failure) {
        int status = "SERVICE_SCOPE_FORBIDDEN".equals(failure.getMessage()) ? 403 : 409;
        return ResponseEntity.status(status)
                .body(ApiResponse.error(status, "Routing rejected", Map.of("errorCode", failure.getMessage())));
    }

    @Hidden
    @Operation(summary = "Route order items to prep areas (Internal)",
            description = "Called by order-service to resolve prep areas (Kitchen, Bar, etc.) for each line item upon placing an order.")
    @PostMapping(value = {"/v1/kitchen/route-items", "/route-items"},
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<RouteItemsResponse>> routeItems(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantIdHeader,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody RouteItemsRequest request) {

        if (!secretVerifier.isAuthorized(internalSecret)) {
            log.warn("[SECURITY ALERT] Rejecting unauthorized internal route items request");
            throw new UnauthorizedException("Unauthorized: Missing or invalid internal gateway/service secret");
        }

        if (tenantIdHeader != null && !TenantContextHolder.hasTenantId()) {
            TenantContextHolder.setTenantId(tenantIdHeader);
        }

        RouteItemsResponse response = routingService.routeItems(branchId, request);
        return ResponseEntity.ok(ApiResponse.success(response, "Items routed to prep areas successfully"));
    }
}
