package com.bf.cashflow;

import com.bf.cashflow.dto.request.OrderRefundPayload;
import com.bf.cashflow.shift.CounterClient;
import com.bf.common.dto.ApiResponse;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/internal/cashflow")
public class InternalCashflowController {

    public record VerifyShiftRequest(@NotNull UUID shiftId) {}

    public record OrderPaidPayload(
            @NotNull UUID eventId,
            @NotNull UUID tenantId,
            @NotNull UUID branchId,
            @NotNull UUID shiftId,
            @NotNull UUID orderId,
            @Schema(
                            types = {"string", "null"},
                            format = "uuid",
                            description =
                                    "Always present for the current producer. Nullable only for"
                                            + " legacy single-payment deliveries keyed by orderId.")
                    UUID paymentId,
            @NotNull @Pattern(regexp = "CASH|VIETQR|CARD|OTHER") String paymentMethod,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 0)
                    BigDecimal amount,
            Instant occurredAt) {}

    public record DurableAck(UUID eventId, boolean durable) {}

    private final CashShiftService shiftService;
    private final CounterClient counters;
    private final String orderSecret;
    private final JsonMapper json;

    public InternalCashflowController(
            CashShiftService shiftService,
            @Value("${cashflow.order-secret}") String orderSecret,
            JsonMapper json) {
        this(shiftService, orderSecret, json, null);
    }

    @Autowired
    public InternalCashflowController(
            CashShiftService shiftService,
            @Value("${cashflow.order-secret}") String orderSecret,
            JsonMapper json,
            CounterClient counters) {
        this.counters = counters;
        if (orderSecret.isBlank()) {
            throw new IllegalArgumentException("Order service credential required");
        }
        this.shiftService = shiftService;
        this.orderSecret = orderSecret;
        this.json = json;
    }

    @PostMapping("/verify-shift")
    public ApiResponse<CashShiftService.ShiftView> verifyShift(
            @RequestHeader(value = "X-Internal-Secret", required = false) String suppliedSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody VerifyShiftRequest request) {
        verifyOrderSecret(suppliedSecret);
        if (tenantId == null || branchId == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Missing tenant or branch header");
        }

        var shift = shiftService.verifyShift(tenantId, branchId, request.shiftId());
        if (shift.deviceId() != null) {
            var status = counters.deviceStatus(tenantId, branchId, shift.deviceId());
            shift =
                    new CashShiftService.ShiftView(
                            shift.shiftId(),
                            shift.tenantId(),
                            shift.branchId(),
                            shift.status(),
                            shift.openedBy(),
                            shift.openedAt(),
                            shift.closedBy(),
                            shift.closedAt(),
                            shift.initialBalance(),
                            shift.actualCashBalance(),
                            shift.deviceId(),
                            status);
        }
        return ApiResponse.success(shift);
    }

    @PostMapping("/receive")
    @Operation(
            summary = "Record one committed Order payment",
            description =
                    "Records each payment independently of Order PAID. An exact event replay or a"
                        + " new event alias with identical payment business content returns a"
                        + " durable ACK without adding cashbook money. A reused event/payment"
                        + " identity with different content returns 409. ACK is returned only after"
                        + " the transaction commits. Legacy single-payment payloads without"
                        + " paymentId retain orderId identity.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "200",
                description = "Committed receipt or matching replay"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "400",
                description = "Invalid payment or header/body scope mismatch"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "401",
                description = "Invalid service credential"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "409",
                description = "Event or payment identity/content conflict")
    })
    public ApiResponse<DurableAck> receive(
            @RequestHeader(value = "X-Internal-Secret", required = false) String suppliedSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody OrderPaidPayload payload) {
        verifyOrderScope(suppliedSecret, tenantId, branchId, payload.tenantId(), payload.branchId());

        String rawJson = json.writeValueAsString(payload);
        shiftService.recordOrderPayment(
                tenantId,
                branchId,
                payload.shiftId(),
                payload.orderId(),
                payload.paymentId(),
                payload.eventId(),
                payload.paymentMethod(),
                payload.amount(),
                rawJson);
        return ApiResponse.success(new DurableAck(payload.eventId(), true));
    }

    @PostMapping("/refund")
    @Operation(
            summary = "Record one committed Order refund",
            description =
                    "Records an OUT cashbook entry for a refunded Order payment. Exact replay"
                            + " returns a durable ACK without duplicating outflow.")
    public ApiResponse<DurableAck> refund(
            @RequestHeader(value = "X-Internal-Secret", required = false) String suppliedSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody OrderRefundPayload payload) {
        verifyOrderScope(suppliedSecret, tenantId, branchId, payload.tenantId(), payload.branchId());

        String rawJson = json.writeValueAsString(payload);
        shiftService.recordOrderRefund(
                tenantId,
                branchId,
                payload.shiftId(),
                payload.orderId(),
                payload.refundId(),
                payload.eventId(),
                payload.paymentMethod(),
                payload.amount(),
                rawJson);
        return ApiResponse.success(new DurableAck(payload.eventId(), true));
    }

    private void verifyOrderSecret(String suppliedSecret) {
        if (suppliedSecret == null
                || !MessageDigest.isEqual(
                        orderSecret.getBytes(StandardCharsets.UTF_8),
                        suppliedSecret.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid internal secret");
        }
    }

    private void verifyOrderScope(
            String suppliedSecret,
            UUID headerTenantId,
            UUID headerBranchId,
            UUID bodyTenantId,
            UUID bodyBranchId) {
        verifyOrderSecret(suppliedSecret);
        if (headerTenantId == null
                || headerBranchId == null
                || !headerTenantId.equals(bodyTenantId)
                || !headerBranchId.equals(bodyBranchId)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Tenant or branch header mismatch");
        }
    }
}
