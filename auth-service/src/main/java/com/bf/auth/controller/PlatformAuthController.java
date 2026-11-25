package com.bf.auth.controller;

import com.bf.auth.dto.request.Enable2FaRequest;
import com.bf.auth.dto.request.PlatformLoginRequest;
import com.bf.auth.dto.request.Setup2FaRequest;
import com.bf.auth.dto.request.Verify2FaRequest;
import com.bf.auth.dto.response.PlatformAuthTokenResponse;
import com.bf.auth.dto.response.PlatformLoginResponse;
import com.bf.auth.dto.response.Setup2FaResponse;
import com.bf.auth.service.PlatformAuthService;
import com.bf.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequestMapping("/api/v1/platform/auth")
@RequiredArgsConstructor
@Tag(name = "Platform Admin Authentication (2FA)",
     description = "Quy trình đăng nhập và xác thực 2 bước (TOTP/2FA) bắt buộc cho Quản trị viên nền tảng (SUPER_ADMIN)")
public class PlatformAuthController {

    private final PlatformAuthService platformAuthService;

    @Operation(
            summary = "Đăng nhập Portal quản trị nền tảng (Bước 1)",
            description = "Password verification issues an opaque purpose-bound challenge: MFA_VERIFY for an existing factor, or MFA_INITIAL_ENROLL only with explicit bootstrap authorization. The account episode lasts at most 5 minutes with 5 failed attempts; issuing another challenge retires its predecessor without resetting the episode."
    )
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Purpose-bound MFA challenge issued; no management JWT",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")), useReturnTypeSchema = true),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Invalid request",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Invalid credentials, proof, code, consumed challenge or absolute deadline exceeded",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Challenge purpose or explicit bootstrap authorization does not permit this operation",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Duplicate resource, identity state changed, inconsistent lifecycle or write conflict",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429", description = "MFA challenge or account episode failed-attempt budget exhausted",
                headers = {@Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")), @Header(name = "Retry-After", description = "Seconds until the account MFA episode permits another attempt", schema = @Schema(type = "integer", format = "int64", minimum = "1"))},
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Required identity dependency unavailable",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class)))
    })
    @PostMapping("/login")
    public ResponseEntity<ApiResponse<PlatformLoginResponse>> login(
            @Valid @RequestBody PlatformLoginRequest request,
            HttpServletRequest httpRequest
    ) {
        String ipAddress = getClientIp(httpRequest);
        String userAgent = getUserAgent(httpRequest);
        PlatformLoginResponse response = platformAuthService.login(request, ipAddress, userAgent);
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(response, response.message()));
    }

    @Operation(
            summary = "Khởi tạo thiết lập 2FA (Setup 2FA)",
            description = "Requires an unexpired MFA_INITIAL_ENROLL challenge and explicit bootstrap authorization for a factorless account. Returns the same pending secret and QR URI on retry within that challenge lifetime. Existing factors cannot be replaced."
    )
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Authorized pending initial factor and QR URI; unchanged on exact setup retry",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")), useReturnTypeSchema = true),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Invalid request",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Invalid credentials, proof, code, consumed challenge or absolute deadline exceeded",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Challenge purpose or explicit bootstrap authorization does not permit this operation",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Duplicate resource, identity state changed, inconsistent lifecycle or write conflict",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429", description = "MFA challenge or account episode failed-attempt budget exhausted",
                headers = {@Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")), @Header(name = "Retry-After", description = "Seconds until the account MFA episode permits another attempt", schema = @Schema(type = "integer", format = "int64", minimum = "1"))},
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Required identity dependency unavailable",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class)))
    })
    @PostMapping("/2fa/setup")
    public ResponseEntity<ApiResponse<Setup2FaResponse>> setup2Fa(
            @Valid @RequestBody Setup2FaRequest request
    ) {
        Setup2FaResponse response = platformAuthService.setup2Fa(request);
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(response, "2FA setup secret generated successfully"));
    }

    @Operation(
            summary = "Xác nhận và kích hoạt 2FA lần đầu (Enable 2FA)",
            description = "Requires MFA_INITIAL_ENROLL and the pending factor's TOTP code. Atomically installs the first factor, consumes the bootstrap authorization and challenge, and commits the required audit record before returning a platform JWT. Factor replacement is not supported."
    )
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "First factor, bootstrap consume, challenge consume and required audit committed",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")), useReturnTypeSchema = true),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Invalid request",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Invalid credentials, proof, code, consumed challenge or absolute deadline exceeded",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Challenge purpose or explicit bootstrap authorization does not permit this operation",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Duplicate resource, identity state changed, inconsistent lifecycle or write conflict",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429", description = "MFA challenge or account episode failed-attempt budget exhausted",
                headers = {@Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")), @Header(name = "Retry-After", description = "Seconds until the account MFA episode permits another attempt", schema = @Schema(type = "integer", format = "int64", minimum = "1"))},
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Required identity dependency unavailable",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class)))
    })
    @PostMapping("/2fa/enable")
    public ResponseEntity<ApiResponse<PlatformAuthTokenResponse>> enable2Fa(
            @Valid @RequestBody Enable2FaRequest request,
            HttpServletRequest httpRequest
    ) {
        String ipAddress = getClientIp(httpRequest);
        String userAgent = getUserAgent(httpRequest);
        PlatformAuthTokenResponse response = platformAuthService.enable2Fa(request, ipAddress, userAgent);
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(response, "2FA enabled successfully. Authenticated as SUPER_ADMIN."));
    }

    @Operation(
            summary = "Xác thực mã 2FA và cấp quyền truy cập (Bước 2)",
            description = "Requires an unexpired MFA_VERIFY challenge and the existing factor's TOTP code. Atomically consumes the challenge and commits the required audit record before returning a platform JWT. Failed attempts consume the shared account episode budget; exhaustion returns 429 with Retry-After."
    )
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Existing factor verified, challenge consumed and required audit committed",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")), useReturnTypeSchema = true),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Invalid request",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Invalid credentials, proof, code, consumed challenge or absolute deadline exceeded",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Challenge purpose or explicit bootstrap authorization does not permit this operation",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Duplicate resource, identity state changed, inconsistent lifecycle or write conflict",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429", description = "MFA challenge or account episode failed-attempt budget exhausted",
                headers = {@Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")), @Header(name = "Retry-After", description = "Seconds until the account MFA episode permits another attempt", schema = @Schema(type = "integer", format = "int64", minimum = "1"))},
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Required identity dependency unavailable",
                headers = @Header(name = "Cache-Control", description = "Contains no-store for identity responses", schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class)))
    })
    @PostMapping("/verify-2fa")
    public ResponseEntity<ApiResponse<PlatformAuthTokenResponse>> verify2Fa(
            @Valid @RequestBody Verify2FaRequest request,
            HttpServletRequest httpRequest
    ) {
        String ipAddress = getClientIp(httpRequest);
        String userAgent = getUserAgent(httpRequest);
        PlatformAuthTokenResponse response = platformAuthService.verify2Fa(request, ipAddress, userAgent);
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(response, "2FA verification successful. Authenticated as SUPER_ADMIN."));
    }

    private String getClientIp(HttpServletRequest request) {
        String xfHeader = request.getHeader("X-Forwarded-For");
        if (xfHeader == null || xfHeader.isBlank()) {
            return request.getRemoteAddr();
        }
        return xfHeader.split(",")[0].trim();
    }

    private String getUserAgent(HttpServletRequest request) {
        String ua = request.getHeader("User-Agent");
        return (ua != null && !ua.isBlank()) ? ua : "Unknown";
    }
}
