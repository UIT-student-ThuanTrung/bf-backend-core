package com.bf.auth.service.impl;

import com.bf.auth.service.AuthSqlScope;

import com.bf.auth.dto.request.ForgotPasswordRequest;
import com.bf.auth.dto.request.OwnerLoginRequest;
import com.bf.auth.dto.request.ResetPasswordRequest;
import com.bf.auth.dto.request.SwitchTenantRequest;
import com.bf.auth.dto.response.OwnerLoginResponse;
import com.bf.auth.dto.response.OwnerMfaResponses.LoginResult;
import com.bf.auth.dto.response.SwitchTenantResponse;
import com.bf.auth.dto.response.TenantSummaryResponse;
import com.bf.auth.dto.response.UserSummaryResponse;
import com.bf.auth.dto.response.ValidateResetTokenResponse;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.service.EmailService;
import com.bf.auth.service.JwtTokenService;
import com.bf.auth.service.LoginAttemptService;
import com.bf.auth.service.OwnerAuthService;
import com.bf.auth.service.OwnerMfaService;
import com.bf.auth.service.PasswordResetTokenService;
import com.bf.auth.service.StaffSessionService;
import com.bf.auth.service.TokenRevocationService;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.exception.UnauthorizedException;
import org.springframework.security.access.AccessDeniedException;
import com.bf.common.multitenancy.TenantContextHolder;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class OwnerAuthServiceImpl implements OwnerAuthService {

    private final AuthSqlScope sqlScope;
    private final UserRepository userRepository;
    private final TenantRepository tenantRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenService jwtTokenService;
    private final LoginAttemptService loginAttemptService;
    private final PasswordResetTokenService passwordResetTokenService;
    private final EmailService emailService;
    private final TokenRevocationService tokenRevocationService;
    private final OwnerMfaService ownerMfaService;

    @Autowired(required = false)
    private StaffSessionService staffSessionService;

    @Value("${security.auth.reset-token-expiration-minutes:30}")
    private int resetTokenExpirationMinutes = 30;

    @Override
    @Transactional
    public OwnerLoginResponse login(OwnerLoginRequest request) {
        User user = authenticateOwner(request);
        ownerMfaService.challengeFor(user, request.tenantId(), false);
        return issueOwnerSession(user, request.tenantId());
    }

    @Override
    @Transactional
    public LoginResult authenticateWithMfa(OwnerLoginRequest request) {
        User user = authenticateOwner(request);
        var challenge = ownerMfaService.challengeFor(user, request.tenantId(), true);
        return challenge != null ? challenge : issueOwnerSession(user, request.tenantId());
    }

    @Override
    public OwnerLoginResponse verifyMfa(String challengeToken, String code) {
        return ownerMfaService.verify(challengeToken, code,
                owner -> issueOwnerSession(owner.user(), owner.tenantId()));
    }

    private User authenticateOwner(OwnerLoginRequest request) {
        String normalizedEmail = request.email().toLowerCase(Locale.ROOT).trim();

        // 1. Kiểm tra tài khoản có đang bị khóa tạm thời hay không
        if (loginAttemptService.isBlocked(normalizedEmail)) {
            long remainingSeconds = loginAttemptService.getRemainingLockoutSeconds(normalizedEmail);
            long minutes = Math.max(1, remainingSeconds / 60);
            log.warn(
                    "Login rejected for blocked account '{}' ({} seconds remaining)",
                    normalizedEmail,
                    remainingSeconds);
            throw new UnauthorizedException(
                    "Account is temporarily locked due to too many failed login attempts. Please"
                            + " try again in "
                            + minutes
                            + " minute(s) or reset your password.");
        }

        // 2. Tìm kiếm User theo email trong System Scope (Bypass tenant filter)
        sqlScope.ownerLogin(normalizedEmail);
        User user =
                TenantContextHolder.executeAsSystem(
                                () -> userRepository.lockOwnerByEmail(normalizedEmail))
                        .orElse(null);

        // 3. Kiểm tra tính hợp lệ của mật khẩu và vai trò OWNER
        if (user == null
                || !"OWNER".equalsIgnoreCase(user.getRoleCode())
                || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            loginAttemptService.recordLoginFailure(normalizedEmail);
            if (user != null
                    && "OWNER".equalsIgnoreCase(user.getRoleCode())
                    && UserStatus.ACTIVE.equals(user.getStatus())
                    && loginAttemptService.isBlocked(normalizedEmail)) {
                Instant lockedUntil =
                        Instant.now()
                                .plusSeconds(
                                        loginAttemptService.getRemainingLockoutSeconds(
                                                normalizedEmail));
                try {
                    emailService.sendLoginLockoutEmail(
                            user.getEmail(), user.getFullName(), lockedUntil);
                } catch (RuntimeException deliveryFailure) {
                    // Delivery failure must not clear the lock or reveal whether an account exists.
                    log.error("Owner login lockout notification could not be delivered");
                }
            }
            log.warn("Failed owner login attempt for email '{}'", normalizedEmail);
            throw new UnauthorizedException("Invalid email or password");
        }

        // 4. Kiểm tra trạng thái tài khoản
        if (UserStatus.PENDING_STORE.equals(user.getStatus())) {
            throw new BadRequestException(
                    "Account has not completed store setup. Please create your store first.");
        }
        if (!UserStatus.ACTIVE.equals(user.getStatus())) {
            throw new UnauthorizedException(
                    "Account is inactive or locked. Please contact support.");
        }

        // 5. Đăng nhập thành công -> Xóa các lần thử sai và cờ khóa
        loginAttemptService.recordLoginSuccess(normalizedEmail);

        return user;
    }

    private OwnerLoginResponse issueOwnerSession(User user, UUID requestedTenantId) {
        // 6. Lấy danh sách gian hàng thuộc quyền sở hữu của OWNER
        List<Tenant> ownedTenants =
                TenantContextHolder.executeAsSystem(
                        () -> tenantRepository.findAllByOwnerId(user.getId()));

        if (ownedTenants.isEmpty()) {
            throw new BadRequestException("No active store found associated with this account.");
        }

        // 7. Xác định gian hàng làm việc hiện tại
        Tenant selectedTenant;
        if (requestedTenantId != null) {
            selectedTenant =
                    ownedTenants.stream()
                            .filter(t -> t.getId().equals(requestedTenantId))
                            .findFirst()
                            .orElseThrow(
                                    () ->
                                            new BadRequestException(
                                                    "Selected store is not owned by this account or"
                                                            + " does not exist."));
        } else if (user.getTenantId() != null) {
            selectedTenant =
                    ownedTenants.stream()
                            .filter(t -> t.getId().equals(user.getTenantId()))
                            .findFirst()
                            .orElse(ownedTenants.get(0));
        } else {
            selectedTenant = ownedTenants.get(0);
        }

        if (selectedTenant.getStatus() != TenantStatus.ACTIVE) {
            throw new BadRequestException(
                    "The selected store '" + selectedTenant.getTenantName() + "' is not active.");
        }

        // 8. Cấp phát RSA-256 JWT mang thông tin tenant đã chọn
        String token =
                jwtTokenService.generateStaffToken(
                        user, selectedTenant.getId(), StaffSessionService.ACCESS_SECONDS);
        long expiresIn = StaffSessionService.ACCESS_SECONDS;

        UserSummaryResponse userSummary =
                new UserSummaryResponse(
                        user.getId(),
                        user.getEmail(),
                        user.getFullName(),
                        user.getRoleCode(),
                        user.getStatus().name());

        TenantSummaryResponse currentTenantSummary =
                new TenantSummaryResponse(
                        selectedTenant.getId(),
                        selectedTenant.getTenantCode(),
                        selectedTenant.getTenantName(),
                        selectedTenant.getStatus().name());

        List<TenantSummaryResponse> availableTenants =
                ownedTenants.stream()
                        .map(
                                t ->
                                        new TenantSummaryResponse(
                                                t.getId(),
                                                t.getTenantCode(),
                                                t.getTenantName(),
                                                t.getStatus().name()))
                        .toList();

        log.info(
                "Owner '{}' (ID: {}) logged in successfully. Current store: '{}' ({})",
                user.getEmail(),
                user.getId(),
                selectedTenant.getTenantName(),
                selectedTenant.getId());

        OwnerLoginResponse response =
                new OwnerLoginResponse(
                        token,
                        "Bearer",
                        expiresIn,
                        userSummary,
                        currentTenantSummary,
                        availableTenants);
        if (staffSessionService != null) {
            StaffSessionService.RefreshGrant grant =
                    staffSessionService.issueRefreshForAccess(user, selectedTenant.getId(), token);
            if (grant.refreshToken() != null) {
                response = response.withRefresh(grant.refreshToken(), grant.refreshExpiresAt());
            }
        }
        return response;
    }

    @Override
    @Transactional(readOnly = true)
    public SwitchTenantResponse switchTenant(UUID userId, SwitchTenantRequest request) {
        log.info(
                "Switch tenant requested by user ID '{}' to target tenant ID '{}'",
                userId,
                request.tenantId());

        sqlScope.subject(userId);
        User user =
                TenantContextHolder.executeAsSystem(() -> userRepository.findById(userId))
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "User not found with ID: " + userId));

        if (!"OWNER".equalsIgnoreCase(user.getRoleCode())) {
            throw new UnauthorizedException("Only store owners can switch tenant workspaces.");
        }

        Tenant targetTenant =
                TenantContextHolder.executeAsSystem(
                                () -> tenantRepository.findById(request.tenantId()))
                        .filter(tenant -> user.getId().equals(tenant.getOwnerId()))
                        .orElseThrow(() -> {
                            log.warn("Owner tenant switch denied for actor={}", userId);
                            return new AccessDeniedException("Store access denied");
                        });

        if (targetTenant.getStatus() != TenantStatus.ACTIVE) {
            throw new BadRequestException(
                    "Store '" + targetTenant.getTenantName() + "' is not active.");
        }

        String newToken =
                jwtTokenService.generateStaffToken(
                        user, targetTenant.getId(), StaffSessionService.ACCESS_SECONDS);
        long expiresIn = StaffSessionService.ACCESS_SECONDS;

        TenantSummaryResponse currentTenantSummary =
                new TenantSummaryResponse(
                        targetTenant.getId(),
                        targetTenant.getTenantCode(),
                        targetTenant.getTenantName(),
                        targetTenant.getStatus().name());

        log.info(
                "Owner '{}' successfully switched active workspace to store '{}' ({})",
                user.getEmail(),
                targetTenant.getTenantName(),
                targetTenant.getId());

        return new SwitchTenantResponse(newToken, "Bearer", expiresIn, currentTenantSummary);
    }

    @Override
    @Transactional
    public void forgotPassword(ForgotPasswordRequest request) {
        String normalizedEmail = request.email().toLowerCase(Locale.ROOT).trim();
        log.info("Forgot password requested for email: '{}'", normalizedEmail);

        sqlScope.ownerLogin(normalizedEmail);
        User user =
                TenantContextHolder.executeAsSystem(
                                () -> userRepository.findByEmail(normalizedEmail))
                        .orElse(null);

        // Anti-User Enumeration: Chỉ gửi email khi user hợp lệ, nhưng luôn trả về HTTP 200 cho
        // client
        if (user != null
                && UserStatus.ACTIVE.equals(user.getStatus())
                && "OWNER".equalsIgnoreCase(user.getRoleCode())) {
            String rawToken = passwordResetTokenService.generateAndSaveToken(user);
            Instant expiresAt = Instant.now().plus(resetTokenExpirationMinutes, ChronoUnit.MINUTES);
            try {
                emailService.sendPasswordResetEmail(
                        user.getEmail(), user.getFullName(), rawToken, expiresAt);
            } catch (RuntimeException deliveryFailure) {
                // Preserve the generic response even when the email provider is unavailable.
                log.error("Password recovery email could not be delivered");
            }
            log.info("Password recovery request handled for owner email '{}'", normalizedEmail);
        } else {
            log.info(
                    "Forgot password ignored for non-existent or ineligible user email '{}'",
                    normalizedEmail);
        }
    }

    @Override
    @Transactional
    public void resetPassword(ResetPasswordRequest request) {
        log.info("Processing password reset with token");

        // Consume before any password mutation, in this same physical transaction.
        UUID userId = passwordResetTokenService.consumeToken(request.token());

        sqlScope.subject(userId);
        // 2. Lấy thông tin User sở hữu token
        User user =
                userRepository
                        .findById(userId)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "User not found associated with reset token"));

        // 3. Cập nhật mật khẩu mới được băm BCrypt
        user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
        userRepository.save(user);

        // 5. THU HỒI TOÀN BỘ PHIÊN ĐĂNG NHẬP CŨ TRÊN GATEWAY & AUTH-SERVICE
        tokenRevocationService.revokeAllUserTokens(user.getId());

        // 6. Xóa trạng thái khóa tài khoản nếu có
        loginAttemptService.recordLoginSuccess(user.getEmail());

        log.info(
                "Password reset successfully for user '{}' (ID: {}). All prior sessions revoked.",
                user.getEmail(),
                user.getId());
    }

    @Override
    @Transactional(readOnly = true)
    public ValidateResetTokenResponse validateResetToken(String rawToken) {
        boolean valid = passwordResetTokenService.isTokenValid(rawToken);
        return new ValidateResetTokenResponse(
                valid, valid ? "Reset token is valid" : "Invalid or expired password reset link");
    }
}
