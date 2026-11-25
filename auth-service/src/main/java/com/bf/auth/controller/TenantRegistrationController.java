package com.bf.auth.controller;

import com.bf.auth.dto.request.CreateStoreRequest;
import com.bf.auth.dto.request.RegisterAccountRequest;
import com.bf.common.dto.ApiResponse;
import com.bf.auth.dto.response.CreateStoreResponse;
import com.bf.auth.dto.response.RegisterAccountResponse;
import com.bf.auth.service.TenantRegistrationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestHeader;
import io.swagger.v3.oas.annotations.Parameter;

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
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Pending account and registration proof issued",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")), useReturnTypeSchema = true),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Invalid request",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Duplicate resource, identity state changed, inconsistent lifecycle or write conflict",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Required identity dependency unavailable",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class)))
    })
    @PostMapping("/account")
    public ResponseEntity<ApiResponse<RegisterAccountResponse>> registerAccount(
            @Valid @RequestBody RegisterAccountRequest request
    ) {
        RegisterAccountResponse response = tenantRegistrationService.registerAccount(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .header("Cache-Control", "no-store")
                .body(ApiResponse.created(response, "Owner account registered successfully. Please proceed to create your store."));
    }

    /**
     * Step 2 (KiotViet style): Create store / tenant for registered account
     */
    @Operation(
            summary = "Bước 2: Tạo gian hàng / chi nhánh mới (Create Store)",
            description = "First store only. Requires the unexpired account-bound registration proof issued by step 1. An exact committed retry within the proof lifetime returns the stored receipt; a conflicting retry is rejected with 409. Public additional-store creation is unavailable."
    )
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "First store committed or exact committed receipt replayed",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")), useReturnTypeSchema = true),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Invalid request",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing, invalid, expired or foreign registration proof",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Duplicate resource, identity state changed, inconsistent lifecycle or write conflict",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Required identity dependency unavailable",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class)))
    })
    @PostMapping("/store")
    public ResponseEntity<ApiResponse<CreateStoreResponse>> createStore(
            @Valid @RequestBody CreateStoreRequest request,
            @Parameter(required = true, description = "Opaque step-1 proof; never a user identifier")
            @RequestHeader(name = "X-Registration-Proof", required = false) String proof
    ) {
        CreateStoreResponse response = tenantRegistrationService.createStore(request, proof);
        return ResponseEntity.status(HttpStatus.CREATED)
                .header("Cache-Control", "no-store")
                .body(ApiResponse.created(response, "Store created successfully. You can now log in and manage your business."));
    }
}
