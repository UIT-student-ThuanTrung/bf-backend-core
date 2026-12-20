package com.bf.auth.controller;

import com.bf.auth.exception.RevocationOperationException;
import com.bf.auth.service.ShiftApprovalPinService;
import com.bf.auth.service.ShiftApprovalPinService.Decision;
import com.bf.auth.service.ShiftApprovalPinService.DiscountApprover;
import com.bf.auth.service.TokenRevocationService;
import com.bf.common.dto.ApiResponse;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth/device-switch")
@PreAuthorize("hasAnyRole('CASHIER','WAITER','KITCHEN','STOREKEEPER','MANAGER')")
public class DeviceSwitchController {
    private final ShiftApprovalPinService pins;
    private final TokenRevocationService revocations;

    public DeviceSwitchController(ShiftApprovalPinService pins, TokenRevocationService revocations) {
        this.pins = pins;
        this.revocations = revocations;
    }

    public record SwitchRequest(UUID approverId, String pin) {
        @Override
        public String toString() {
            return "SwitchRequest[redacted]";
        }
    }

    @GetMapping("/approvers")
    public ResponseEntity<ApiResponse<List<DiscountApprover>>> deviceSwitchApprovers() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(pins.deviceApprovers(), "Eligible approvers"));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<Boolean>> approveDeviceSwitch(
            @RequestBody SwitchRequest input, HttpServletRequest request) {
        String auth = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7) || auth.substring(7).isBlank()) {
            throw new RevocationOperationException(401);
        }
        Decision decision = pins.verifyDeviceSwitch(input.approverId(), input.pin());
        if (decision != Decision.DEVICE_SWITCH_VERIFIED) {
            throw new RevocationOperationException(decision == Decision.LOCKED ? 429 : 403);
        }
        revocations.revokeToken(auth.substring(7).trim());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, RefreshCookieSupport.buildClearCookie().toString())
                .body(ApiResponse.success(true, "Device session ended"));
    }
}
