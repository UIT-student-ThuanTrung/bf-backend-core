package com.bf.auth.controller;

import com.bf.auth.dto.request.CreateStoreRequest;
import com.bf.auth.dto.request.RegisterAccountRequest;
import com.bf.auth.dto.response.ApiResponse;
import com.bf.auth.dto.response.CreateStoreResponse;
import com.bf.auth.dto.response.RegisterAccountResponse;
import com.bf.auth.service.TenantRegistrationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth/registration")
@RequiredArgsConstructor
public class TenantRegistrationController {

    private final TenantRegistrationService tenantRegistrationService;

    /**
     * Step 1 (KiotViet style): Register owner personal account
     */
    @PostMapping("/account")
    public ResponseEntity<ApiResponse<RegisterAccountResponse>> registerAccount(
            @Valid @RequestBody RegisterAccountRequest request
    ) {
        RegisterAccountResponse response = tenantRegistrationService.registerAccount(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(response, "Owner account registered successfully. Please proceed to create your store."));
    }

    /**
     * Step 2 (KiotViet style): Create store / tenant for registered account
     */
    @PostMapping("/store")
    public ResponseEntity<ApiResponse<CreateStoreResponse>> createStore(
            @Valid @RequestBody CreateStoreRequest request
    ) {
        CreateStoreResponse response = tenantRegistrationService.createStore(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(response, "Store created successfully. You can now log in and manage your business."));
    }
}
