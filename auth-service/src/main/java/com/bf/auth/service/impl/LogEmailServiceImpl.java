package com.bf.auth.service.impl;

import com.bf.auth.service.EmailService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * Triển khai EmailService ghi log ra Console/Logger phục vụ môi trường Dev/Test/CI.
 * Sẵn sàng thay thế hoặc bổ sung SmtpEmailService khi tích hợp mail server sản xuất.
 */
@Slf4j
@Service
public class LogEmailServiceImpl implements EmailService {

    @Value("${security.auth.reset-password-base-url:http://localhost:3000/reset-password}")
    private String resetPasswordBaseUrl;

    @Override
    public void sendPasswordResetEmail(String toEmail, String recipientName, String rawToken, Instant expiresAt) {
        String resetLink = resetPasswordBaseUrl + "?token=" + rawToken;
        log.info("================================================================================");
        log.info("[MOCK EMAIL DISPATCH] Password Reset Link for User: {} <{}>", recipientName, toEmail);
        log.info("Reset Link: {}", resetLink);
        log.info("Expires At: {}", expiresAt);
        log.info("Note: This link is valid for single-use only.");
        log.info("================================================================================");
    }
}
