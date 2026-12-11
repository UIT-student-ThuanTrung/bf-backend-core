package com.bf.auth.service;

import java.time.Instant;

/** Dịch vụ gửi email thông báo và liên kết đặt lại mật khẩu. */
public interface EmailService {

    /**
     * Gửi email chứa liên kết đặt lại mật khẩu cho người dùng.
     *
     * @param toEmail Địa chỉ email người nhận
     * @param recipientName Tên người nhận
     * @param rawToken Mã token khôi phục chưa băm
     * @param expiresAt Thời điểm hết hạn của liên kết
     */
    void sendPasswordResetEmail(
            String toEmail, String recipientName, String rawToken, Instant expiresAt);

    void sendLoginLockoutEmail(String toEmail, String recipientName, Instant lockedUntil);
}
