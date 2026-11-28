package com.bf.auth.service.impl;

import com.bf.auth.entity.PasswordResetToken;
import com.bf.auth.entity.User;
import com.bf.auth.repository.PasswordResetTokenRepository;
import com.bf.auth.service.PasswordResetTokenService;
import com.bf.common.exception.BadRequestException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.UUID;

/**
 * Triển khai dịch vụ sinh và xác thực Password Reset Token theo OWASP Token Hashing Pattern.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PasswordResetTokenServiceImpl implements PasswordResetTokenService {

    private final PasswordResetTokenRepository passwordResetTokenRepository;
    private final SecureRandom secureRandom = new SecureRandom();

    @Value("${security.auth.reset-token-expiration-minutes:30}")
    private int resetTokenExpirationMinutes;

    @Override
    @Transactional
    public String generateAndSaveToken(User user) {
        // 1. Sinh 32-byte ngẫu nhiên bảo mật cao (256-bit entropy)
        byte[] randomBytes = new byte[32];
        secureRandom.nextBytes(randomBytes);
        String rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);

        // 2. Băm SHA-256 chuỗi raw token để lưu vào database
        String tokenHash = hashToken(rawToken);

        // 3. Tính thời điểm hết hạn (mặc định 30 phút)
        Instant expiresAt = Instant.now().plus(resetTokenExpirationMinutes, ChronoUnit.MINUTES);

        // 4. Lưu thực thể PasswordResetToken
        PasswordResetToken resetToken = PasswordResetToken.builder()
                .userId(user.getId())
                .tokenHash(tokenHash)
                .expiresAt(expiresAt)
                .used(false)
                .build();

        passwordResetTokenRepository.save(resetToken);

        log.info("Generated password reset token for user ID '{}' (Expires in {} minutes)",
                user.getId(), resetTokenExpirationMinutes);

        return rawToken;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID consumeToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new BadRequestException("Invalid or expired password reset link");
        }

        String tokenHash = hashToken(rawToken);

        PasswordResetToken token = passwordResetTokenRepository.lockByTokenHash(tokenHash)
                .orElseThrow(() -> new BadRequestException("Invalid or expired password reset link"));
        if (passwordResetTokenRepository.consumeIfUsable(token.getId(), token.getUserId(), tokenHash) != 1) {
            throw new BadRequestException("Invalid or expired password reset link");
        }
        // The managed entity is read-only in this operation; never save it over the native CAS.
        return token.getUserId();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isTokenValid(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return false;
        }
        String tokenHash = hashToken(rawToken);
        return passwordResetTokenRepository
                .findByTokenHashAndUsedFalseAndExpiresAtAfter(tokenHash, Instant.now())
                .isPresent();
    }

    /**
     * Băm chuỗi token thô bằng thuật toán SHA-256 sang dạng chuỗi Hex.
     */
    public static String hashToken(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(rawToken.getBytes(StandardCharsets.UTF_8));
            StringBuilder hexString = new StringBuilder();
            for (byte b : hash) {
                String hex = Integer.toHexString(0xff & b);
                if (hex.length() == 1) {
                    hexString.append('0');
                }
                hexString.append(hex);
            }
            return hexString.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm is not available in JDK", e);
        }
    }
}
