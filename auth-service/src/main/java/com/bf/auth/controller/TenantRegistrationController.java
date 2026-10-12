package com.bf.auth.controller;

import com.bf.auth.dto.request.CreateStoreRequest;
import com.bf.auth.dto.request.RegisterAccountRequest;
import com.bf.auth.dto.response.ApiResponse;
import com.bf.auth.dto.response.CreateStoreResponse;
import com.bf.auth.dto.response.RegisterAccountResponse;
import com.bf.auth.service.TenantRegistrationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "US-01: Tenant Registration", description = "Quy trình đăng ký tài khoản chủ quán và khởi tạo gian hàng F&B (Mô hình SaaS KiotViet)")
public class TenantRegistrationController {

    private final TenantRegistrationService tenantRegistrationService;

    /**
     * Step 1 (KiotViet style): Register owner personal account
     */
    @Operation(
            summary = "Bước 1: Đăng ký tài khoản chủ quán (Owner Account)",
            description = "Tạo tài khoản cá nhân của chủ quán với Email, Số điện thoại và Họ tên. Trạng thái ban đầu là PENDING_STORE."
    )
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
    @Operation(
            summary = "Bước 2: Tạo gian hàng / chi nhánh mới (Create Store)",
            description = "Khởi tạo gian hàng mới với mã tenant_code độc lập, liên kết với ownerId. Một chủ quán có thể tạo nhiều gian hàng."
    )
    @PostMapping("/store")
    public ResponseEntity<ApiResponse<CreateStoreResponse>> createStore(
            @Valid @RequestBody CreateStoreRequest request
    ) {
        CreateStoreResponse response = tenantRegistrationService.createStore(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(response, "Store created successfully. You can now log in and manage your business."));
    }
}
