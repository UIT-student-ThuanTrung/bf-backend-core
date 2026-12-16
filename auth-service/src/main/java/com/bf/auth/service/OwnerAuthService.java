package com.bf.auth.service;

import com.bf.auth.dto.request.ForgotPasswordRequest;
import com.bf.auth.dto.request.OwnerLoginRequest;
import com.bf.auth.dto.request.ResetPasswordRequest;
import com.bf.auth.dto.request.SwitchTenantRequest;
import com.bf.auth.dto.response.OwnerLoginResponse;
import com.bf.auth.dto.response.OwnerMfaResponses.LoginResult;
import com.bf.auth.dto.response.SwitchTenantResponse;
import com.bf.auth.dto.response.ValidateResetTokenResponse;

import java.util.UUID;

/**
 * Service xử lý đăng nhập, quản lý đa gian hàng và khôi phục mật khẩu cho Chủ cửa hàng (OWNER).
 */
public interface OwnerAuthService {

    /**
     * Xác thực đăng nhập của OWNER bằng Email và Mật khẩu.
     * Cung cấp khả năng chọn gian hàng làm việc hoặc tự động chọn gian hàng mặc định.
     */
    OwnerLoginResponse login(OwnerLoginRequest request);

    LoginResult authenticateWithMfa(OwnerLoginRequest request);

    OwnerLoginResponse verifyMfa(String challengeToken, String code);

    /**
     * Chuyển đổi ngữ cảnh gian hàng làm việc sang một chi nhánh khác do OWNER sở hữu.
     */
    SwitchTenantResponse switchTenant(UUID userId, SwitchTenantRequest request);

    /**
     * Tiếp nhận yêu cầu quên mật khẩu, sinh token và kích hoạt gửi email đặt lại.
     */
    void forgotPassword(ForgotPasswordRequest request);

    /**
     * Xác thực token khôi phục và cập nhật mật khẩu mới, đồng thời thu hồi mọi phiên đăng nhập cũ.
     */
    void resetPassword(ResetPasswordRequest request);

    /**
     * Kiểm tra tính hợp lệ của token đặt lại mật khẩu.
     */
    ValidateResetTokenResponse validateResetToken(String rawToken);
}
