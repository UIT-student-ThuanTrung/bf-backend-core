package com.bf.auth.controller;

import com.bf.auth.dto.request.ForgotPasswordRequest;
import com.bf.auth.dto.request.OwnerLoginRequest;
import com.bf.auth.dto.request.ResetPasswordRequest;
import com.bf.auth.dto.request.SwitchTenantRequest;
import com.bf.auth.dto.response.OwnerLoginResponse;
import com.bf.auth.dto.response.SwitchTenantResponse;
import com.bf.auth.dto.response.ValidateResetTokenResponse;
import com.bf.auth.service.OwnerAuthService;
import com.bf.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
@Tag(
        name = "US-20: Owner Authentication & Password Recovery",
        description = "Đăng nhập Web Admin bằng email/mật khẩu, chọn chi nhánh và khôi phục mật khẩu khi quên"
)
public class OwnerAuthController {

    private final OwnerAuthService ownerAuthService;

    @Operation(
            summary = "Đăng nhập Web Admin cho Chủ cửa hàng (OWNER)",
            description = "Xác thực danh tính bằng email và mật khẩu độ bảo mật cao, "
                    + "trả về token RSA-256 JWT gắn với gian hàng làm việc."
    )
    @PostMapping("/login")
    public ResponseEntity<ApiResponse<OwnerLoginResponse>> login(
            @Valid @RequestBody OwnerLoginRequest request
    ) {
        OwnerLoginResponse response = ownerAuthService.login(request);
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok();
        if (response.refreshToken() != null && !response.refreshToken().isBlank()) {
            builder.header(
                    HttpHeaders.SET_COOKIE,
                    RefreshCookieSupport.buildRefreshCookie(
                                    response.refreshToken(), response.refreshExpiresAt())
                            .toString());
        }
        return builder.body(ApiResponse.success(response, "Authenticated successfully"));
    }

    @Operation(
            summary = "Chuyển đổi gian hàng làm việc (Switch Tenant)",
            description = "Chủ gian hàng sở hữu nhiều chi nhánh chuyển đổi ngữ cảnh làm việc "
                    + "và nhận JWT mới tương ứng với gian hàng mục tiêu."
    )
    @PreAuthorize("hasRole('OWNER')")
    @PostMapping("/switch-tenant")
    public ResponseEntity<ApiResponse<SwitchTenantResponse>> switchTenant(
            Authentication authentication,
            @Valid @RequestBody SwitchTenantRequest request
    ) {
        UUID userId = UUID.fromString(authentication.getName());
        SwitchTenantResponse response = ownerAuthService.switchTenant(userId, request);
        return ResponseEntity.ok(ApiResponse.success(response, "Switched store workspace successfully"));
    }

    @Operation(
            summary = "Yêu cầu khôi phục mật khẩu qua Email (Forgot Password)",
            description = "Tiếp nhận email và gửi liên kết đặt lại mật khẩu có thời hạn 30 phút. "
                    + "Luôn phản hồi thành công để chống tấn công dò quét tài khoản (Anti-Enumeration)."
    )
    @PostMapping("/forgot-password")
    public ResponseEntity<ApiResponse<Void>> forgotPassword(
            @Valid @RequestBody ForgotPasswordRequest request
    ) {
        ownerAuthService.forgotPassword(request);
        return ResponseEntity.ok(ApiResponse.success(
                null, "If your email is registered in our system, you will receive a password reset link shortly."
        ));
    }

    @Operation(
            summary = "Đặt lại mật khẩu mới bằng liên kết khôi phục (Reset Password)",
            description = "Xác thực token một lần (single-use) từ liên kết email và cập nhật mật khẩu mới. "
                    + "Toàn bộ phiên đăng nhập cũ trên mọi thiết bị lập tức bị thu hồi."
    )
    @PostMapping("/reset-password")
    public ResponseEntity<ApiResponse<Void>> resetPassword(
            @Valid @RequestBody ResetPasswordRequest request
    ) {
        ownerAuthService.resetPassword(request);
        return ResponseEntity.ok(ApiResponse.success(
                null, "Password has been reset successfully. Please log in with your new password."
        ));
    }

    @Operation(
            summary = "Kiểm tra tính hợp lệ của token đặt lại mật khẩu",
            description = "Kiểm tra xem liên kết đặt lại mật khẩu còn hiệu lực và chưa được sử dụng hay không "
                    + "trước khi hiển thị form trên Web Admin."
    )
    @GetMapping("/reset-password/validate")
    public ResponseEntity<ApiResponse<ValidateResetTokenResponse>> validateResetToken(
            @RequestParam("token") String token
    ) {
        ValidateResetTokenResponse response = ownerAuthService.validateResetToken(token);
        return ResponseEntity.ok(ApiResponse.success(response, response.message()));
    }
}

