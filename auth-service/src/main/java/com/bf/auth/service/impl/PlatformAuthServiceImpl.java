package com.bf.auth.service.impl;

import com.bf.auth.dto.request.Enable2FaRequest;
import com.bf.auth.dto.request.PlatformLoginRequest;
import com.bf.auth.dto.request.Setup2FaRequest;
import com.bf.auth.dto.request.Verify2FaRequest;
import com.bf.auth.dto.response.AdminProfileResponse;
import com.bf.auth.dto.response.PlatformAuthTokenResponse;
import com.bf.auth.dto.response.PlatformLoginResponse;
import com.bf.auth.dto.response.Setup2FaResponse;
import com.bf.auth.entity.PlatformAuditLog;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.AuditAction;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.repository.PlatformAuditLogRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.service.JwtTokenService;
import com.bf.auth.service.PlatformAuthService;
import com.bf.auth.service.TotpService;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.UnauthorizedException;
import com.bf.common.multitenancy.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformAuthServiceImpl implements PlatformAuthService {

    public static final String MFA_TEMP_PREFIX = "mfa:temp:";
    public static final String MFA_SETUP_PREFIX = "mfa:setup:";
    public static final String MFA_ATTEMPTS_PREFIX = "mfa:attempts:";
    private static final Duration TEMP_TOKEN_TTL = Duration.ofMinutes(5);
    private static final Duration SETUP_TOKEN_TTL = Duration.ofMinutes(10);
    private static final int MAX_2FA_ATTEMPTS = 5;

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final TotpService totpService;
    private final JwtTokenService jwtTokenService;
    private final PlatformAuditLogRepository platformAuditLogRepository;

    @Autowired(required = false)
    private StringRedisTemplate redisTemplate;

    // Fallback in-memory map khi Redis không có trong môi trường test
    private final Map<String, String> localMemoryCache = new ConcurrentHashMap<>();

    @Override
    @Transactional(readOnly = true)
    public PlatformLoginResponse login(PlatformLoginRequest request, String ipAddress, String userAgent) {
        String identifier = request.usernameOrEmail().trim().toLowerCase();

        // 1. Tìm SUPER_ADMIN user trong System Scope (bypass tenant filter)
        User admin = TenantContextHolder.executeAsSystem(() ->
                userRepository.findByEmailAndRoleCode(identifier, "SUPER_ADMIN")
                        .or(() -> userRepository.findByUsernameAndRoleCode(identifier, "SUPER_ADMIN"))
        ).orElse(null);

        // 2. Xác thực mật khẩu
        if (admin == null || !passwordEncoder.matches(request.password(), admin.getPasswordHash())) {
            log.warn("[PLATFORM AUTH] Failed login attempt for identifier '{}' from IP '{}'", identifier, ipAddress);
            throw new UnauthorizedException("Invalid platform admin credentials");
        }

        // 3. Kiểm tra trạng thái tài khoản
        if (admin.getStatus() != UserStatus.ACTIVE) {
            log.warn("[PLATFORM AUTH] Inactive/locked account login attempt: '{}'", identifier);
            throw new UnauthorizedException("Platform admin account is inactive or locked");
        }

        // 4. Tạo token tạm thời cho phiên 2FA (Pre-auth Token)
        String tempToken = UUID.randomUUID().toString();
        setCache(MFA_TEMP_PREFIX + tempToken, admin.getId().toString(), TEMP_TOKEN_TTL);

        boolean setupRequired = !admin.isTwoFactorEnabled() || admin.getTwoFactorSecret() == null || admin.getTwoFactorSecret().isBlank();
        String message = setupRequired
                ? "Two-factor authentication setup is required for your account."
                : "Please enter the 6-digit verification code from your authenticator app.";

        log.info("[PLATFORM AUTH] Step 1 passed for admin '{}' (ID: {}). MFA setup required: {}",
                admin.getUsername(), admin.getId(), setupRequired);

        return new PlatformLoginResponse(true, setupRequired, tempToken, message);
    }

    @Override
    public Setup2FaResponse setup2Fa(Setup2FaRequest request) {
        String userIdStr = getCache(MFA_TEMP_PREFIX + request.tempToken());
        if (userIdStr == null || userIdStr.isBlank()) {
            throw new UnauthorizedException("2FA session expired or invalid. Please log in again.");
        }

        UUID userId = UUID.fromString(userIdStr);
        User admin = TenantContextHolder.executeAsSystem(() ->
                userRepository.findById(userId)
        ).orElseThrow(() -> new UnauthorizedException("Admin user not found"));

        // Sinh secret TOTP mới
        String secret = totpService.generateSecret();
        String qrCodeUri = totpService.generateQrCodeUri(secret, admin.getUsername(), "BusinessPlatform");

        // Lưu secret vào cache tạm thời để chờ xác nhận mã bước cuối
        setCache(MFA_SETUP_PREFIX + request.tempToken(), secret, SETUP_TOKEN_TTL);

        return new Setup2FaResponse(secret, qrCodeUri);
    }

    @Override
    @Transactional
    public PlatformAuthTokenResponse enable2Fa(Enable2FaRequest request, String ipAddress, String userAgent) {
        String userIdStr = getCache(MFA_TEMP_PREFIX + request.tempToken());
        if (userIdStr == null || userIdStr.isBlank()) {
            throw new UnauthorizedException("2FA session expired or invalid. Please log in again.");
        }

        String secret = getCache(MFA_SETUP_PREFIX + request.tempToken());
        if (secret == null || secret.isBlank()) {
            throw new BadRequestException("2FA setup was not initiated. Please call /2fa/setup first.");
        }

        // Xác thực mã 6 số với secret vừa tạo
        boolean isValid = totpService.verifyCode(secret, request.code());
        if (!isValid) {
            throw new UnauthorizedException("Invalid 2FA verification code. Please check your authenticator app.");
        }

        // Lưu secret và kích hoạt 2FA vĩnh viễn cho tài khoản
        UUID userId = UUID.fromString(userIdStr);
        User admin = TenantContextHolder.executeAsSystem(() ->
                userRepository.findById(userId)
        ).orElseThrow(() -> new UnauthorizedException("Admin user not found"));

        admin.setTwoFactorEnabled(true);
        admin.setTwoFactorSecret(secret);
        TenantContextHolder.executeAsSystem(() -> userRepository.save(admin));

        // Xóa cache tạm
        deleteCache(MFA_TEMP_PREFIX + request.tempToken());
        deleteCache(MFA_SETUP_PREFIX + request.tempToken());

        // Ghi log kiểm toán
        recordAuditLog(admin, AuditAction.SUPER_ADMIN_2FA_VERIFY, "Kích hoạt 2FA TOTP thành công", ipAddress, userAgent);

        // Phát hành JWT RS256 token
        return issueAuthToken(admin);
    }

    @Override
    @Transactional
    public PlatformAuthTokenResponse verify2Fa(Verify2FaRequest request, String ipAddress, String userAgent) {
        String userIdStr = getCache(MFA_TEMP_PREFIX + request.tempToken());
        if (userIdStr == null || userIdStr.isBlank()) {
            throw new UnauthorizedException("2FA session expired or invalid. Please log in again.");
        }

        // Chống brute-force 2FA: tối đa 5 lần thử sai
        String attemptsKey = MFA_ATTEMPTS_PREFIX + request.tempToken();
        String attemptsStr = getCache(attemptsKey);
        int attempts = attemptsStr != null ? Integer.parseInt(attemptsStr) : 0;
        if (attempts >= MAX_2FA_ATTEMPTS) {
            deleteCache(MFA_TEMP_PREFIX + request.tempToken());
            deleteCache(attemptsKey);
            log.warn("[PLATFORM AUTH] Max 2FA attempts exceeded for tempToken '{}'", request.tempToken());
            throw new UnauthorizedException("Too many invalid verification attempts. Session terminated.");
        }

        UUID userId = UUID.fromString(userIdStr);
        User admin = TenantContextHolder.executeAsSystem(() ->
                userRepository.findById(userId)
        ).orElseThrow(() -> new UnauthorizedException("Admin user not found"));

        if (!admin.isTwoFactorEnabled() || admin.getTwoFactorSecret() == null) {
            throw new BadRequestException("2FA is not enabled for this account. Please complete 2FA setup first.");
        }

        boolean isValid = totpService.verifyCode(admin.getTwoFactorSecret(), request.code());
        if (!isValid) {
            attempts++;
            setCache(attemptsKey, String.valueOf(attempts), TEMP_TOKEN_TTL);
            log.warn("[PLATFORM AUTH] Invalid 2FA code for admin '{}' (Attempt {}/{})",
                    admin.getUsername(), attempts, MAX_2FA_ATTEMPTS);
            throw new UnauthorizedException("Invalid 2FA verification code. Attempts remaining: " + (MAX_2FA_ATTEMPTS - attempts));
        }

        // Xác thực thành công -> Xóa cờ tạm
        deleteCache(MFA_TEMP_PREFIX + request.tempToken());
        deleteCache(attemptsKey);

        // Ghi log kiểm toán
        recordAuditLog(admin, AuditAction.SUPER_ADMIN_LOGIN, "Đăng nhập xác thực 2 bước (2FA) thành công", ipAddress, userAgent);

        return issueAuthToken(admin);
    }

    private PlatformAuthTokenResponse issueAuthToken(User admin) {
        String token = jwtTokenService.generatePlatformAdminToken(admin);
        long expiresIn = jwtTokenService.getExpirationSeconds();

        AdminProfileResponse profile = new AdminProfileResponse(
                admin.getId(),
                admin.getUsername(),
                admin.getEmail(),
                admin.getFullName(),
                admin.getRoleCode()
        );

        log.info("[PLATFORM AUTH] Issued SUPER_ADMIN JWT token for admin '{}' (ID: {})", admin.getUsername(), admin.getId());
        return new PlatformAuthTokenResponse(token, "Bearer", expiresIn, profile);
    }

    private void recordAuditLog(User admin, AuditAction action, String reason, String ipAddress, String userAgent) {
        try {
            PlatformAuditLog auditLog = PlatformAuditLog.builder()
                    .adminId(admin.getId())
                    .adminUsername(admin.getUsername())
                    .action(action)
                    .details(Map.of("role", admin.getRoleCode(), "email", admin.getEmail() != null ? admin.getEmail() : ""))
                    .reason(reason)
                    .ipAddress(ipAddress)
                    .userAgent(userAgent)
                    .build();
            platformAuditLogRepository.save(auditLog);
        } catch (Exception e) {
            log.error("[AUDIT LOG ERROR] Failed to record platform audit log: {}", e.getMessage(), e);
        }
    }

    // Cache helper methods (Redis with fallback to local concurrent hash map)
    private void setCache(String key, String value, Duration ttl) {
        if (redisTemplate != null) {
            try {
                redisTemplate.opsForValue().set(key, value, ttl);
                return;
            } catch (Exception e) {
                log.warn("Redis write failed for key '{}': {}", key, e.getMessage());
            }
        }
        localMemoryCache.put(key, value);
    }

    private String getCache(String key) {
        if (redisTemplate != null) {
            try {
                return redisTemplate.opsForValue().get(key);
            } catch (Exception e) {
                log.warn("Redis read failed for key '{}': {}", key, e.getMessage());
            }
        }
        return localMemoryCache.get(key);
    }

    private void deleteCache(String key) {
        if (redisTemplate != null) {
            try {
                redisTemplate.delete(key);
                return;
            } catch (Exception e) {
                log.warn("Redis delete failed for key '{}': {}", key, e.getMessage());
            }
        }
        localMemoryCache.remove(key);
    }
}

