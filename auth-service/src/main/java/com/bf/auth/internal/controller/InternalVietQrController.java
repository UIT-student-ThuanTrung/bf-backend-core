package com.bf.auth.internal.controller;

import com.bf.auth.service.SepayService;
import com.bf.auth.service.VietQrMerchantService;
import com.bf.common.dto.ApiResponse;
import com.bf.common.dto.request.VietQrGenerationRequest;
import com.bf.common.dto.request.VietQrLookupRequest;
import com.bf.common.dto.request.VietQrTransfer;
import com.bf.common.dto.response.VietQrCode;
import com.bf.common.dto.response.VietQrToken;
import com.bf.common.security.VietQrCredentials;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import java.util.UUID;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@Hidden
@RestController
@RequestMapping("/internal/v1/vietqr/{tenant}/{branch}")
public class InternalVietQrController {
    private final VietQrMerchantService service;

    private final SepayService sepay;

    private final String internalSecret;

    public InternalVietQrController(VietQrMerchantService service, SepayService sepay,
            @Value("${VIETQR_AUTH_INTERNAL_SECRET:}") String internalSecret) {
        this.service = service;
        this.sepay = sepay;
        this.internalSecret = internalSecret;
    }

    @PostMapping("/issue")
    public ResponseEntity<ApiResponse<VietQrToken>> issue(@PathVariable UUID tenant, @PathVariable UUID branch,
            @RequestHeader(value = VietQrCredentials.AUTH_INTERNAL, defaultValue = "") String secret,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, defaultValue = "") String authorization) {
        requireServiceSecret(secret);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(service.issueToken(tenant, branch, authorization)));
    }

    @PostMapping("/validate")
    public ResponseEntity<ApiResponse<Void>> validate(@PathVariable UUID tenant, @PathVariable UUID branch,
            @RequestHeader(value = VietQrCredentials.AUTH_INTERNAL, defaultValue = "") String secret,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, defaultValue = "") String authorization) {
        requireServiceSecret(secret);
        service.verifyToken(tenant, branch, authorization);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/generate")
    public ResponseEntity<ApiResponse<VietQrCode>> generate(@PathVariable UUID tenant, @PathVariable UUID branch,
            @RequestHeader(value = VietQrCredentials.AUTH_INTERNAL, defaultValue = "") String secret,
            @Valid @RequestBody VietQrGenerationRequest request) {
        requireServiceSecret(secret);
        return ResponseEntity.ok(ApiResponse.success(service.generate(tenant, branch, request)));
    }

    @PostMapping("/confirm-verification")
    public ResponseEntity<ApiResponse<Void>> confirmVerification(
            @PathVariable UUID tenant, @PathVariable UUID branch,
            @RequestHeader(value = VietQrCredentials.AUTH_INTERNAL, defaultValue = "") String secret,
            @Valid @RequestBody VietQrTransfer request) {
        requireServiceSecret(secret);
        service.confirmVerification(tenant, branch, request);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/lookup")
    public ResponseEntity<ApiResponse<List<VietQrTransfer>>> lookup(@PathVariable UUID tenant, @PathVariable UUID branch,
            @RequestHeader(value = VietQrCredentials.AUTH_INTERNAL, defaultValue = "") String secret,
            @Valid @RequestBody VietQrLookupRequest request) {
        requireServiceSecret(secret);
        return ResponseEntity.ok(ApiResponse.success(service.lookup(tenant, branch, request)));
    }

    @PostMapping("/sepay-webhook")
    public ResponseEntity<ApiResponse<VietQrTransfer>> authenticateSepay(@PathVariable UUID tenant,
            @PathVariable UUID branch,
            @RequestHeader(value = VietQrCredentials.AUTH_INTERNAL, defaultValue = "") String secret,
            @RequestHeader(value = "X-SePay-Timestamp", defaultValue = "") String timestamp,
            @RequestHeader(value = "X-SePay-Signature", defaultValue = "") String signature,
            @RequestBody byte[] body) {
        requireServiceSecret(secret);
        return ResponseEntity.ok(ApiResponse.success(sepay.authenticate(tenant, branch, timestamp, signature, body)
                .orElse(null)));
    }

    private void requireServiceSecret(String supplied) {
        if (!VietQrCredentials.matches(internalSecret, supplied)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid VietQR service credential");
        }
    }
}
