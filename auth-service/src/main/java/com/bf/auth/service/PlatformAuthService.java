package com.bf.auth.service;

import com.bf.auth.dto.request.Enable2FaRequest;
import com.bf.auth.dto.request.PlatformLoginRequest;
import com.bf.auth.dto.request.Setup2FaRequest;
import com.bf.auth.dto.request.Verify2FaRequest;
import com.bf.auth.dto.response.PlatformAuthTokenResponse;
import com.bf.auth.dto.response.PlatformLoginResponse;
import com.bf.auth.dto.response.Setup2FaResponse;

public interface PlatformAuthService {

    /**
     * Xác thực thông tin đăng nhập bước 1 của SUPER_ADMIN.
     * Bắt buộc chuyển hướng sang xác thực 2 bước (2FA).
     */
    PlatformLoginResponse login(PlatformLoginRequest request, String ipAddress, String userAgent);

    /**
     * Khởi tạo thông tin thiết lập 2FA (TOTP secret & QR code URI) khi SUPER_ADMIN chưa bật 2FA.
     */
    Setup2FaResponse setup2Fa(Setup2FaRequest request);

    /**
     * Xác nhận mã 6 số lần đầu và kích hoạt 2FA vĩnh viễn cho tài khoản SUPER_ADMIN, đồng thời cấp JWT token.
     */
    PlatformAuthTokenResponse enable2Fa(Enable2FaRequest request, String ipAddress, String userAgent);

    /**
     * Xác thực mã 6 số TOTP bước 2 và cấp phát RSA-256 JWT token cho phiên làm việc của SUPER_ADMIN.
     */
    PlatformAuthTokenResponse verify2Fa(Verify2FaRequest request, String ipAddress, String userAgent);
}

