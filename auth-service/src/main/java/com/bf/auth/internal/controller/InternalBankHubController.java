package com.bf.auth.internal.controller;

import com.bf.auth.dto.request.BankHubNotification;
import com.bf.auth.service.BankHubService;
import com.bf.common.dto.ApiResponse;
import com.bf.common.dto.response.BankHubCredit;
import com.bf.common.security.VietQrCredentials;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@Hidden
@RestController
public class InternalBankHubController {
    private final BankHubService service;

    private final String internalSecret;

    public InternalBankHubController(BankHubService service, @Value("${VIETQR_AUTH_INTERNAL_SECRET:}") String internalSecret) {
        this.service = service;
        this.internalSecret = internalSecret;
    }

    @PostMapping("/internal/v1/bank-hub/ipn")
    public ResponseEntity<ApiResponse<BankHubCredit>> receive(
            @RequestHeader(value = VietQrCredentials.AUTH_INTERNAL, defaultValue = "") String secret,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, defaultValue = "") String authorization,
            @RequestBody BankHubNotification notification) {
        if (!VietQrCredentials.matches(internalSecret, secret)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid Bank Hub internal credential");
        }
        return ResponseEntity.ok(ApiResponse.success(
                service.authenticateCredit(authorization, notification.direction(), notification.transactionId()).orElse(null)));
    }
}
