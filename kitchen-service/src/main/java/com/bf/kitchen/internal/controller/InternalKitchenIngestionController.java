package com.bf.kitchen.internal.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.UnauthorizedException;
import com.bf.common.security.BranchSecurityResolver;
import com.bf.kitchen.internal.dto.KitchenDurableAck;
import com.bf.kitchen.internal.dto.KitchenReceiveRequest;
import com.bf.kitchen.service.KitchenTicketService;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@Hidden
@RestController
@RequestMapping("/internal/v1/kitchen")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Internal Kitchen Ingestion", description = "Internal APIs for order-service to deliver tickets to KDS (US-10, US-11)")
public class InternalKitchenIngestionController {

    private final KitchenTicketService kitchenTicketService;

    @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}")
    private String expectedInternalSecret;

    @Operation(summary = "Receive ticket from order-service (Dine-in)",
            description = "Called by order-service outbox dispatcher when an order batch is sent to kitchen.")
    @PostMapping(value = "/receive", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<KitchenDurableAck>> receiveDineInTicket(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody KitchenReceiveRequest request) {

        validateInternalSecret(internalSecret);
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);

        if (request.getOrderType() == null || request.getOrderType().isBlank()) {
            request.setOrderType("DINE_IN");
        }

        KitchenDurableAck ack = kitchenTicketService.receiveTicket(effectiveBranchId, request);
        return ResponseEntity.ok(ApiResponse.success(ack, "Ticket received and persisted durably"));
    }

    @Operation(summary = "Receive ticket from order-service (Takeaway)",
            description = "Called by order-service outbox dispatcher when a takeaway order batch is sent to kitchen.")
    @PostMapping(value = "/receive-takeaway", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<KitchenDurableAck>> receiveTakeawayTicket(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody KitchenReceiveRequest request) {

        validateInternalSecret(internalSecret);
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);

        request.setOrderType("TAKEAWAY");

        KitchenDurableAck ack = kitchenTicketService.receiveTicket(effectiveBranchId, request);
        return ResponseEntity.ok(ApiResponse.success(ack, "Takeaway ticket received and persisted durably"));
    }

    private void validateInternalSecret(String internalSecret) {
        if (expectedInternalSecret != null && !expectedInternalSecret.isBlank()
                && !expectedInternalSecret.equals(internalSecret)) {
            log.warn("[SECURITY ALERT] Rejecting unauthorized internal kitchen ingestion request");
            throw new UnauthorizedException("Unauthorized: Missing or invalid internal gateway/service secret");
        }
    }
}
