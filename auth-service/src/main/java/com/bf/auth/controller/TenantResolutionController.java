package com.bf.auth.controller;

import com.bf.auth.dto.request.ResolveTenantRequest;
import com.bf.auth.dto.response.ApiResponse;
import com.bf.auth.dto.response.TenantInfoResponse;
import com.bf.auth.service.TenantResolutionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth/tenants")
@RequiredArgsConstructor
public class TenantResolutionController {

    private final TenantResolutionService tenantResolutionService;

    /**
     * US-03 [Stage 1 Login]: Resolve and verify store by tenant code on shared devices (POS/KDS)
     */
    @PostMapping("/resolve")
    public ResponseEntity<ApiResponse<TenantInfoResponse>> resolveTenant(
            @Valid @RequestBody ResolveTenantRequest request
    ) {
        TenantInfoResponse response = tenantResolutionService.resolveTenant(request);
        return ResponseEntity.ok(ApiResponse.success(response, "Store verified successfully"));
    }
}
