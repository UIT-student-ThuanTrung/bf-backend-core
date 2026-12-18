package com.bf.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bf.auth.dto.request.ForgotPasswordRequest;
import com.bf.auth.dto.request.OwnerLoginRequest;
import com.bf.auth.dto.request.ResetPasswordRequest;
import com.bf.auth.dto.request.SwitchTenantRequest;
import com.bf.auth.dto.response.OwnerLoginResponse;
import com.bf.auth.dto.response.SwitchTenantResponse;
import com.bf.auth.dto.response.ValidateResetTokenResponse;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.service.impl.OwnerAuthServiceImpl;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.UnauthorizedException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ExtendWith(MockitoExtension.class)
@DisplayName("Unit Test: OwnerAuthService")
class OwnerAuthServiceTest {

    @Mock private UserRepository userRepository;

    @Mock private TenantRepository tenantRepository;

    @Mock private PasswordEncoder passwordEncoder;

    @Mock private JwtTokenService jwtTokenService;

    @Mock private LoginAttemptService loginAttemptService;

    @Mock private PasswordResetTokenService passwordResetTokenService;

    @Mock private EmailService emailService;

    @Mock private TokenRevocationService tokenRevocationService;
    @Mock private OwnerMfaService ownerMfaService;

    @org.mockito.Mock private AuthSqlScope sqlScope;
    @InjectMocks private OwnerAuthServiceImpl ownerAuthService;

    private User ownerUser;
    private Tenant tenant1;
    private Tenant tenant2;

    @BeforeEach
    void setUp() {
        UUID ownerId = UUID.randomUUID();
        UUID tenant1Id = UUID.randomUUID();
        UUID tenant2Id = UUID.randomUUID();

        ownerUser =
                User.builder()
                        .id(ownerId)
                        .username("owner@trasuatac.com")
                        .email("owner@trasuatac.com")
                        .fullName("Chủ Quán Tắc")
                        .roleCode("OWNER")
                        .status(UserStatus.ACTIVE)
                        .tenantId(tenant1Id)
                        .passwordHash("hashed-password-123")
                        .build();

        tenant1 =
                Tenant.builder()
                        .id(tenant1Id)
                        .tenantCode("trasuatac-cn1")
                        .tenantName("Trà Sữa Tắc Chi Nhánh 1")
                        .ownerId(ownerId)
                        .status(TenantStatus.ACTIVE)
                        .build();

        tenant2 =
                Tenant.builder()
                        .id(tenant2Id)
                        .tenantCode("trasuatac-cn2")
                        .tenantName("Trà Sữa Tắc Chi Nhánh 2")
                        .ownerId(ownerId)
                        .status(TenantStatus.ACTIVE)
                        .build();
    }

    @Test
    @DisplayName("Đăng nhập OWNER thành công: Trả về JWT, current store và danh sách stores")
    void testLogin_Success() {
        OwnerLoginRequest request =
                new OwnerLoginRequest("owner@trasuatac.com", "Password123", null);

        when(loginAttemptService.isBlocked("owner@trasuatac.com")).thenReturn(false);
        when(userRepository.lockOwnerByEmail("owner@trasuatac.com")).thenReturn(Optional.of(ownerUser));
        when(passwordEncoder.matches("Password123", "hashed-password-123")).thenReturn(true);
        when(tenantRepository.findAllByOwnerId(ownerUser.getId()))
                .thenReturn(List.of(tenant1, tenant2));
        when(jwtTokenService.generateStaffToken(ownerUser, tenant1.getId(), 900L))
                .thenReturn("mock-jwt-token");

        OwnerLoginResponse response = ownerAuthService.login(request);

        assertThat(response.accessToken()).isEqualTo("mock-jwt-token");
        assertThat(response.currentTenant().id()).isEqualTo(tenant1.getId());
        assertThat(response.availableTenants()).hasSize(2);
        assertThat(response.user().email()).isEqualTo("owner@trasuatac.com");

        verify(loginAttemptService).recordLoginSuccess("owner@trasuatac.com");
    }

    @Test
    @DisplayName(
            "Đăng nhập thất bại do sai mật khẩu: Ghi nhận số lần sai và ném UnauthorizedException")
    void testLogin_WrongPassword() {
        OwnerLoginRequest request =
                new OwnerLoginRequest("owner@trasuatac.com", "WrongPassword", null);

        when(loginAttemptService.isBlocked("owner@trasuatac.com")).thenReturn(false);
        when(userRepository.lockOwnerByEmail("owner@trasuatac.com")).thenReturn(Optional.of(ownerUser));
        when(passwordEncoder.matches("WrongPassword", "hashed-password-123")).thenReturn(false);

        assertThatThrownBy(() -> ownerAuthService.login(request))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessageContaining("Invalid email or password");

        verify(loginAttemptService).recordLoginFailure("owner@trasuatac.com");
        verify(loginAttemptService, never()).recordLoginSuccess(anyString());
    }

    @Test
    void fifthFailureSendsLockoutNotificationAndStillRejectsLogin() {
        when(loginAttemptService.isBlocked(ownerUser.getEmail())).thenReturn(false, true);
        when(loginAttemptService.getRemainingLockoutSeconds(ownerUser.getEmail())).thenReturn(900L);
        when(userRepository.lockOwnerByEmail(ownerUser.getEmail())).thenReturn(Optional.of(ownerUser));
        when(passwordEncoder.matches("WrongPassword", ownerUser.getPasswordHash()))
                .thenReturn(false);

        assertThatThrownBy(
                        () ->
                                ownerAuthService.login(
                                        new OwnerLoginRequest(
                                                ownerUser.getEmail(), "WrongPassword", null)))
                .isInstanceOf(UnauthorizedException.class);

        verify(emailService)
                .sendLoginLockoutEmail(
                        eq(ownerUser.getEmail()), eq(ownerUser.getFullName()), any(Instant.class));
        verify(loginAttemptService).recordLoginFailure(ownerUser.getEmail());
        verifyNoInteractions(jwtTokenService);
    }

    @Test
    void lockoutEmailFailureNeverClearsLockOrIssuesToken() {
        when(loginAttemptService.isBlocked(ownerUser.getEmail())).thenReturn(false, true);
        when(userRepository.lockOwnerByEmail(ownerUser.getEmail())).thenReturn(Optional.of(ownerUser));
        when(passwordEncoder.matches("WrongPassword", ownerUser.getPasswordHash()))
                .thenReturn(false);
        doThrow(new IllegalStateException("test provider unavailable"))
                .when(emailService)
                .sendLoginLockoutEmail(anyString(), anyString(), any(Instant.class));

        assertThatThrownBy(
                        () ->
                                ownerAuthService.login(
                                        new OwnerLoginRequest(
                                                ownerUser.getEmail(), "WrongPassword", null)))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessage("Invalid email or password");

        verify(loginAttemptService, never()).recordLoginSuccess(anyString());
        verifyNoInteractions(jwtTokenService);
    }

    @Test
    @DisplayName("Đăng nhập bị từ chối do tài khoản đang bị khóa tạm thời")
    void testLogin_AccountLocked() {
        OwnerLoginRequest request =
                new OwnerLoginRequest("owner@trasuatac.com", "Password123", null);

        when(loginAttemptService.isBlocked("owner@trasuatac.com")).thenReturn(true);
        when(loginAttemptService.getRemainingLockoutSeconds("owner@trasuatac.com"))
                .thenReturn(600L);

        assertThatThrownBy(() -> ownerAuthService.login(request))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessageContaining("temporarily locked");

        verify(userRepository, never()).lockOwnerByEmail(anyString());
    }

    @Test
    @DisplayName("Đăng nhập với tài khoản PENDING_STORE: Ném BadRequestException")
    void testLogin_PendingStore() {
        ownerUser.setStatus(UserStatus.PENDING_STORE);
        OwnerLoginRequest request =
                new OwnerLoginRequest("owner@trasuatac.com", "Password123", null);

        when(loginAttemptService.isBlocked("owner@trasuatac.com")).thenReturn(false);
        when(userRepository.lockOwnerByEmail("owner@trasuatac.com")).thenReturn(Optional.of(ownerUser));
        when(passwordEncoder.matches("Password123", "hashed-password-123")).thenReturn(true);

        assertThatThrownBy(() -> ownerAuthService.login(request))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Account has not completed store setup");
    }

    @Test
    @DisplayName("Chuyển đổi gian hàng (switch-tenant) sang chi nhánh 2 thành công")
    void testSwitchTenant_Success() {
        SwitchTenantRequest request = new SwitchTenantRequest(tenant2.getId());

        when(userRepository.findById(ownerUser.getId())).thenReturn(Optional.of(ownerUser));
        when(tenantRepository.findById(tenant2.getId())).thenReturn(Optional.of(tenant2));
        when(jwtTokenService.generateStaffToken(ownerUser, tenant2.getId(), 900L))
                .thenReturn("new-jwt-token-cn2");

        SwitchTenantResponse response = ownerAuthService.switchTenant(ownerUser.getId(), request);

        assertThat(response.accessToken()).isEqualTo("new-jwt-token-cn2");
        assertThat(response.currentTenant().id()).isEqualTo(tenant2.getId());
    }

    @Test
    @DisplayName("Chuyển đổi gian hàng thất bại khi OWNER không sở hữu gian hàng mục tiêu")
    void testSwitchTenant_UnauthorizedStore() {
        UUID otherOwnerTenantId = UUID.randomUUID();
        Tenant otherTenant =
                Tenant.builder()
                        .id(otherOwnerTenantId)
                        .tenantCode("other-store")
                        .tenantName("Quán Người Khác")
                        .ownerId(UUID.randomUUID()) // Khác ownerUser.getId()
                        .status(TenantStatus.ACTIVE)
                        .build();

        SwitchTenantRequest request = new SwitchTenantRequest(otherOwnerTenantId);

        when(userRepository.findById(ownerUser.getId())).thenReturn(Optional.of(ownerUser));
        when(tenantRepository.findById(otherOwnerTenantId)).thenReturn(Optional.of(otherTenant));

        assertThatThrownBy(() -> ownerAuthService.switchTenant(ownerUser.getId(), request))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("Store access denied");
    }

    @Test
    @DisplayName("Quên mật khẩu: Email tồn tại -> Sinh token và gửi email")
    void testForgotPassword_ValidEmail() {
        ForgotPasswordRequest request = new ForgotPasswordRequest("owner@trasuatac.com");

        when(userRepository.findByEmail("owner@trasuatac.com")).thenReturn(Optional.of(ownerUser));
        when(passwordResetTokenService.generateAndSaveToken(ownerUser))
                .thenReturn("raw-secret-token");

        ownerAuthService.forgotPassword(request);

        verify(passwordResetTokenService).generateAndSaveToken(ownerUser);
        verify(emailService)
                .sendPasswordResetEmail(
                        eq("owner@trasuatac.com"),
                        eq("Chủ Quán Tắc"),
                        eq("raw-secret-token"),
                        any(Instant.class));
    }

    @Test
    @DisplayName(
            "Quên mật khẩu (Anti-Enumeration): Email không tồn tại -> Bỏ qua gửi email mà không báo"
                    + " lỗi")
    void testForgotPassword_NonExistentEmail_SilentSuccess() {
        ForgotPasswordRequest request = new ForgotPasswordRequest("unknown@example.com");

        when(userRepository.findByEmail("unknown@example.com")).thenReturn(Optional.empty());

        ownerAuthService.forgotPassword(request);

        verify(passwordResetTokenService, never()).generateAndSaveToken(any());
        verify(emailService, never())
                .sendPasswordResetEmail(anyString(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("Đặt lại mật khẩu: Cập nhật password mới, đánh dấu used và thu hồi mọi phiên cũ")
    void testResetPassword_Success() {
        ResetPasswordRequest request =
                new ResetPasswordRequest("valid-raw-token", "NewSecurePassword123@");

        when(passwordResetTokenService.consumeToken("valid-raw-token"))
                .thenReturn(ownerUser.getId());
        when(userRepository.findById(ownerUser.getId())).thenReturn(Optional.of(ownerUser));
        when(passwordEncoder.encode("NewSecurePassword123@")).thenReturn("new-bcrypt-hash");

        ownerAuthService.resetPassword(request);

        assertThat(ownerUser.getPasswordHash()).isEqualTo("new-bcrypt-hash");
        verify(userRepository).save(ownerUser);
        var order =
                inOrder(
                        passwordResetTokenService,
                        userRepository,
                        passwordEncoder,
                        tokenRevocationService);
        order.verify(passwordResetTokenService).consumeToken("valid-raw-token");
        order.verify(userRepository).findById(ownerUser.getId());
        order.verify(passwordEncoder).encode("NewSecurePassword123@");
        order.verify(userRepository).save(ownerUser);
        order.verify(tokenRevocationService).revokeAllUserTokens(ownerUser.getId());
        verify(tokenRevocationService).revokeAllUserTokens(ownerUser.getId());
        verify(loginAttemptService).recordLoginSuccess(ownerUser.getEmail());
    }

    @Test
    void rejectedConsumptionCannotChangePasswordOrRevoke() {
        when(passwordResetTokenService.consumeToken("used-token"))
                .thenThrow(new BadRequestException("Invalid or expired password reset link"));
        assertThatThrownBy(
                        () ->
                                ownerAuthService.resetPassword(
                                        new ResetPasswordRequest(
                                                "used-token", "NewSecurePassword123@")))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(
                userRepository, passwordEncoder, tokenRevocationService, loginAttemptService);
    }

    @Test
    @DisplayName("Validate reset token")
    void testValidateResetToken() {
        when(passwordResetTokenService.isTokenValid("raw-token")).thenReturn(true);
        ValidateResetTokenResponse response = ownerAuthService.validateResetToken("raw-token");
        assertThat(response.valid()).isTrue();

        when(passwordResetTokenService.isTokenValid("invalid-token")).thenReturn(false);
        ValidateResetTokenResponse invalidResponse =
                ownerAuthService.validateResetToken("invalid-token");
        assertThat(invalidResponse.valid()).isFalse();
    }
}
