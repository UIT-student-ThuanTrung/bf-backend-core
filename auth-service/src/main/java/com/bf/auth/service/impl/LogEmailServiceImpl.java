package com.bf.auth.service.impl;

import com.bf.auth.service.EmailService;

import lombok.extern.slf4j.Slf4j;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * Mock dành riêng cho local/dev/test: chỉ ghi diagnostic, không gửi email hoặc log recovery
 * credential. Các môi trường khác phải cung cấp EmailService thực; không có production fallback.
 */
@Slf4j
@Service
@Profile("!prod & !production & !smtp & (local | dev | test)")
public class LogEmailServiceImpl implements EmailService {

    @Override
    public void sendPasswordResetEmail(
            String toEmail, String recipientName, String rawToken, Instant expiresAt) {
        log.info("[MOCK EMAIL DISPATCH] Non-production adapter: no email was sent.");
    }

    @Override
    public void sendLoginLockoutEmail(String toEmail, String recipientName, Instant lockedUntil) {
        log.info("[MOCK EMAIL DISPATCH] Non-production adapter: no lockout email was sent.");
    }
}
