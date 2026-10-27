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
            description = "Xác thực danh tính bằng email/username và mật khẩu, trả về mã phiên tạm thời (tempToken) để tiếp tục xác thực 2 bước (2FA)."
    )
    @PostMapping("/login")
    public ResponseEntity<ApiResponse<PlatformLoginResponse>> login(
            @Valid @RequestBody PlatformLoginRequest request,
            HttpServletRequest httpRequest
    ) {
        String ipAddress = getClientIp(httpRequest);
        String userAgent = getUserAgent(httpRequest);
        PlatformLoginResponse response = platformAuthService.login(request, ipAddress, userAgent);
        return ResponseEntity.ok(ApiResponse.success(response, response.message()));
    }

    @Operation(
            summary = "Khởi tạo thiết lập 2FA (Setup 2FA)",
            description = "Sinh khóa bí mật Base32 và URI mã QR cho ứng dụng Authenticator (Google Authenticator / Authy) khi tài khoản chưa bật 2FA."
    )
    @PostMapping("/2fa/setup")
    public ResponseEntity<ApiResponse<Setup2FaResponse>> setup2Fa(
            @Valid @RequestBody Setup2FaRequest request
    ) {
        Setup2FaResponse response = platformAuthService.setup2Fa(request);
        return ResponseEntity.ok(ApiResponse.success(response, "2FA setup secret generated successfully"));
    }

    @Operation(
            summary = "Xác nhận và kích hoạt 2FA lần đầu (Enable 2FA)",
            description = "Xác thực mã 6 số lần đầu tiên để kích hoạt vĩnh viễn 2FA cho tài khoản và nhận JWT token đăng nhập."
    )
    @PostMapping("/2fa/enable")
    public ResponseEntity<ApiResponse<PlatformAuthTokenResponse>> enable2Fa(
            @Valid @RequestBody Enable2FaRequest request,
            HttpServletRequest httpRequest
    ) {
        String ipAddress = getClientIp(httpRequest);
        String userAgent = getUserAgent(httpRequest);
        PlatformAuthTokenResponse response = platformAuthService.enable2Fa(request, ipAddress, userAgent);
        return ResponseEntity.ok(ApiResponse.success(response, "2FA enabled successfully. Authenticated as SUPER_ADMIN."));
    }

    @Operation(
            summary = "Xác thực mã 2FA và cấp quyền truy cập (Bước 2)",
            description = "Xác thực mã TOTP 6 chữ số từ ứng dụng Authenticator và cấp phát RSA-256 JWT Token cho vai trò SUPER_ADMIN."
    )
    @PostMapping("/verify-2fa")
    public ResponseEntity<ApiResponse<PlatformAuthTokenResponse>> verify2Fa(
            @Valid @RequestBody Verify2FaRequest request,
            HttpServletRequest httpRequest
    ) {
        String ipAddress = getClientIp(httpRequest);
        String userAgent = getUserAgent(httpRequest);
        PlatformAuthTokenResponse response = platformAuthService.verify2Fa(request, ipAddress, userAgent);
        return ResponseEntity.ok(ApiResponse.success(response, "2FA verification successful. Authenticated as SUPER_ADMIN."));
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
