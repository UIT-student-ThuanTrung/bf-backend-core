package com.bf.auth.controller;

import com.bf.auth.dto.response.VietQrVerificationResponse;
import com.bf.auth.service.VietQrMerchantService;
import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;
import java.security.Principal;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@PreAuthorize("hasRole('OWNER')")
@RequestMapping("/api/v1/auth/branches/{branchId}/payment-settings/vietqr-verification")
public class VietQrVerificationController {
    private final VietQrMerchantService service;

    @PostMapping
    public ResponseEntity<ApiResponse<VietQrVerificationResponse>> start(
            @PathVariable UUID branchId, Principal principal) {
        var response = service.startVerification(
                TenantContextHolder.requireTenantId(), branchId, UUID.fromString(principal.getName()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(response));
    }
}
