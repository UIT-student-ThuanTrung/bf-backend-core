package com.bf.cashflow;

import com.bf.common.dto.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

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
            UUID paymentId,
            @NotNull String paymentMethod,
            @NotNull BigDecimal amount,
            Instant occurredAt
    ) {}

    public record DurableAck(UUID eventId, boolean durable) {}

    private final CashShiftService shiftService;
    private final String orderSecret;
    private final JsonMapper json;

    public InternalCashflowController(
            CashShiftService shiftService,
            @Value("${cashflow.order-secret}") String orderSecret,
            JsonMapper json
    ) {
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
            @Valid @RequestBody VerifyShiftRequest request
    ) {
        if (suppliedSecret == null || !MessageDigest.isEqual(orderSecret.getBytes(StandardCharsets.UTF_8), suppliedSecret.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid internal secret");
        }
        if (tenantId == null || branchId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing tenant or branch header");
        }

        var shift = shiftService.verifyShift(tenantId, branchId, request.shiftId());
        return ApiResponse.success(shift);
    }

    @PostMapping("/receive")
    public ApiResponse<DurableAck> receive(
            @RequestHeader(value = "X-Internal-Secret", required = false) String suppliedSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody OrderPaidPayload payload
    ) {
        if (suppliedSecret == null || !MessageDigest.isEqual(orderSecret.getBytes(StandardCharsets.UTF_8), suppliedSecret.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid internal secret");
        }
        if (tenantId == null || branchId == null || !tenantId.equals(payload.tenantId()) || !branchId.equals(payload.branchId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tenant or branch header mismatch");
        }

        String rawJson = json.writeValueAsString(payload);
        shiftService.recordOrderPayment(
                tenantId, branchId, payload.shiftId(), payload.orderId(), payload.paymentId(),
                payload.eventId(), payload.paymentMethod(), payload.amount(), rawJson
        );
        return ApiResponse.success(new DurableAck(payload.eventId(), true));
    }
}
