package com.bf.kitchen.internal.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.UnauthorizedException;
import com.bf.kitchen.dto.request.CancelKitchenItemDto;
import com.bf.kitchen.dto.request.PreparationQuery;
import com.bf.kitchen.dto.response.PreparationFacts;
import com.bf.kitchen.dto.request.KitchenEventDto;
import com.bf.kitchen.dto.request.ModifyKitchenItemDto;
import com.bf.kitchen.dto.request.MoveTableKitchenDto;
import com.bf.kitchen.dto.request.TakeawayKitchenEventDto;
import com.bf.kitchen.internal.dto.KitchenDurableAck;
import com.bf.kitchen.mapper.KitchenReceiveCommandMapper;
import com.bf.kitchen.security.OrderRoutingSecurityConfig;
import com.bf.kitchen.service.KitchenTicketReceiveService;
import com.bf.kitchen.service.KitchenTicketReceiveService.Admission;
import com.bf.kitchen.service.KitchenTicketReceiveService.Receipt;
import com.bf.kitchen.service.KitchenTicketReceiveService.ReceiveCommand;
import com.bf.kitchen.service.KitchenTicketReceiveService.ReceiveRejected;
import com.bf.kitchen.service.KitchenTicketReceiveService.Rejection;
import com.bf.kitchen.service.KitchenTicketUpdateService;

import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/internal/kitchen")
@Hidden
@RequiredArgsConstructor
@Tag(
        name = "Internal Kitchen Receiver",
        description =
                "Internal APIs for order-service to deliver kitchen tickets, cancellations,"
                        + " modifications, and table moves with durable ACK (US-10, US-11, US-29)")
public class InternalKitchenReceiverController {

    private final KitchenTicketReceiveService receiveService;

    private final KitchenTicketUpdateService updateService;

    @Value("${kitchen.order-secret:${KITCHEN_ORDER_SECRET:}}")
    private String orderSecret;

    @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:}}")
    private String gatewaySecret;

    @ExceptionHandler(ReceiveRejected.class)
    ResponseEntity<ApiResponse<Void>> receiptFailure(ReceiveRejected failure) {
        int status = failure.reason() == Rejection.INVALID_RECEIPT ? 400 : 409;
        return ResponseEntity.status(status)
                .body(
                        ApiResponse.error(
                                status,
                                "Receipt rejected",
                                Map.of("errorCode", failure.reason().name())));
    }

    private Admission validateCaller(String supplied, String action) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null
                && auth.getPrincipal() instanceof OrderRoutingSecurityConfig.ServicePrincipal) {
            OrderRoutingSecurityConfig.require(action);
            return Admission.SERVICE;
        }
        validateSecret(supplied);
        return Admission.LEGACY;
    }

    @Operation(summary = "Receive dine-in ticket batch (Internal)")
    @PostMapping(
            value = "/receive",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<KitchenDurableAck>> receive(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody KitchenEventDto event) {

        Admission admission = validateCaller(internalSecret, "KITCHEN_TICKET_RECEIVE_DINE_IN");
        requireScope(tenantId, branchId);

        ReceiveCommand command = KitchenReceiveCommandMapper.toDineInCommand(event, tenantId, branchId, admission);
        Receipt receipt = event.serviceMode() == null ? receiveService.receive(command)
                : receiveService.receive(command, event.serviceMode());
        KitchenDurableAck response = new KitchenDurableAck(receipt.eventId(), receipt.durable());
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @Operation(summary = "Receive takeaway ticket batch (Internal)")
    @PostMapping(
            value = "/receive-takeaway",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<KitchenDurableAck>> receiveTakeaway(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody TakeawayKitchenEventDto event) {

        Admission admission = validateCaller(internalSecret, "KITCHEN_TICKET_RECEIVE_TAKEAWAY");
        requireScope(tenantId, branchId);

        ReceiveCommand command = KitchenReceiveCommandMapper.toTakeawayCommand(event, tenantId, branchId, admission);
        Receipt receipt = event.serviceMode() == null ? receiveService.receive(command)
                : receiveService.receive(command, event.serviceMode());
        KitchenDurableAck response = new KitchenDurableAck(receipt.eventId(), receipt.durable());
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @Operation(summary = "Cancel kitchen ticket item (Internal - US-10, US-29)")
    @PostMapping(
            value = "/cancel-item",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<KitchenDurableAck>> cancelItem(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody CancelKitchenItemDto event) {

        validateSecret(internalSecret);
        requireScope(tenantId, branchId);

        try {
            updateService.cancelItem(tenantId, branchId, event);
        } catch (IllegalStateException failure) {
            if (event.expectedPartStates() != null && "Kitchen preparation changed".equals(failure.getMessage())) {
                return ResponseEntity.badRequest().header("X-Kitchen-Rejection", "PREPARATION_CHANGED")
                        .body(ApiResponse.error(400, "PREPARATION_CHANGED"));
            }
            throw failure;
        }
        return ResponseEntity.ok(ApiResponse.success(new KitchenDurableAck(event.eventId(), true)));
    }

    @Operation(summary = "Modify kitchen ticket item after send (Internal - US-10, US-29)")
    @PostMapping(
            value = "/modify-item",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<KitchenDurableAck>> modifyItem(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody ModifyKitchenItemDto event) {

        validateSecret(internalSecret);
        requireScope(tenantId, branchId);

        updateService.modifyItem(tenantId, branchId, event);
        return ResponseEntity.ok(ApiResponse.success(new KitchenDurableAck(event.eventId(), true)));
    }

    @Operation(summary = "Notify kitchen of table move (Internal)")
    @PostMapping(
            value = "/move-table",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<KitchenDurableAck>> moveTable(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody MoveTableKitchenDto event) {

        validateSecret(internalSecret);
        requireScope(tenantId, branchId);

        updateService.moveTable(tenantId, branchId, event);
        return ResponseEntity.ok(ApiResponse.success(new KitchenDurableAck(event.eventId(), true)));
    }

    @PostMapping("/item-progress")
    public ApiResponse<PreparationFacts> preparation(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody PreparationQuery query) {
        validateSecret(internalSecret);
        requireScope(tenantId, branchId);
        return ApiResponse.success(updateService.preparation(tenantId, branchId, query.orderItemId()));
    }

    private void requireScope(UUID tenantId, UUID branchId) {
        if (tenantId == null || branchId == null) {
            throw new UnauthorizedException("Missing tenant or branch header");
        }
    }

    private void validateSecret(String supplied) {
        if (orderSecret == null
                || orderSecret.isBlank()
                || supplied == null
                || supplied.isBlank()
                || orderSecret.equals(gatewaySecret)
                || !MessageDigest.isEqual(
                        orderSecret.getBytes(StandardCharsets.UTF_8),
                        supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new UnauthorizedException("Invalid internal secret");
        }
    }
}
