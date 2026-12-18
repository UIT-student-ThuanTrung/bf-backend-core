package com.bf.gateway.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.gateway.service.VietQrGatewayService;
import io.swagger.v3.oas.annotations.Hidden;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@Hidden
@RestController
@RequiredArgsConstructor
public class SepayWebhookController {
    private final VietQrGatewayService payments;

    @PostMapping(value = "/sepay/{tenant}/{branch}/webhook", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<ApiResponse<Void>>> receive(@PathVariable UUID tenant, @PathVariable UUID branch,
            @RequestHeader(value = "X-SePay-Timestamp", defaultValue = "") String timestamp,
            @RequestHeader(value = "X-SePay-Signature", defaultValue = "") String signature,
            @RequestBody byte[] body) {
        return payments.receiveSepay(tenant, branch, timestamp, signature, body)
                .thenReturn(ResponseEntity.ok(ApiResponse.success(null)));
    }

    @PostMapping(value = "/sepay/bank-hub/ipn", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<ApiResponse<Void>>> bankHub(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, defaultValue = "") String authorization,
            @RequestBody byte[] body) {
        return payments.receiveBankHub(authorization, body).thenReturn(ResponseEntity.ok(ApiResponse.success(null)));
    }
}
