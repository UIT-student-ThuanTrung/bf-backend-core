package com.bf.order.internal.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.order.domain.OrderFailure;
import com.bf.order.persistence.OrderShiftSeal;

import io.swagger.v3.oas.annotations.Hidden;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

@Hidden
@RestController
public class InternalShiftController {
    private final OrderShiftSeal shifts;
    private final String credential;

    public InternalShiftController(
            OrderShiftSeal shifts,
            @Value("${order.dependencies.cashflow.secret:}") String credential) {
        this.shifts = shifts;
        this.credential = credential;
    }

    @PostMapping("/internal/v1/orders/shifts/{shiftId}/seal")
    public ApiResponse<OrderShiftSeal.Summary> seal(
            @PathVariable UUID shiftId,
            @RequestParam(defaultValue = "false") boolean preview,
            @RequestHeader(value = "X-Cashflow-Credential", required = false) String supplied) {
        if (credential.isBlank()
                || supplied == null
                || !MessageDigest.isEqual(
                        credential.getBytes(StandardCharsets.UTF_8),
                        supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new OrderFailure(403, "CASHFLOW_REQUIRED");
        }
        return ApiResponse.success(shifts.summary(shiftId, !preview));
    }
}
