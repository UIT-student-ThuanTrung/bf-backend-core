package com.bf.auth.service;

import com.bf.auth.dto.request.Enable2FaRequest;
import com.bf.auth.dto.request.PlatformLoginRequest;
import com.bf.auth.dto.request.Setup2FaRequest;
import com.bf.auth.dto.request.Verify2FaRequest;
import com.bf.auth.dto.response.PlatformAuthTokenResponse;
import com.bf.auth.dto.response.PlatformLoginResponse;
import com.bf.auth.dto.response.Setup2FaResponse;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.repository.PlatformAuditLogRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.service.impl.PlatformAuthServiceImpl;
import com.bf.common.exception.UnauthorizedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Unit Test: PlatformAuthService")
class PlatformAuthServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private TotpService totpService;

    @Mock
    private JwtTokenService jwtTokenService;

    @Mock
    private PlatformAuditLogRepository platformAuditLogRepository;

    @InjectMocks
    private PlatformAuthServiceImpl platformAuthService;

    private User superAdminUser;
    private final String rawPassword = "PlatformPassword123@";
    private final String encodedPassword = "$2a$10$hashedpassword...";

    @BeforeEach
    void setUp() {
        superAdminUser = User.builder()
                .id(UUID.randomUUID())
                .username("superadmin")
                .email("admin@platform.com")
                .fullName("System Administrator")
                .passwordHash(encodedPassword)
                .roleCode("SUPER_ADMIN")
                .status(UserStatus.ACTIVE)
                .twoFactorEnabled(true)
                .twoFactorSecret("JBSWY3DPEHPK3PXP")
                .build();
    }

    @Test
    @DisplayName("Đăng nhập bước 1 thành công khi đã bật 2FA -> yêu cầu nhập mã 2FA")
    void testLogin_Success_2FaAlreadyEnabled() {
        when(userRepository.findByEmailAndRoleCode("admin@platform.com", "SUPER_ADMIN"))
                .thenReturn(Optional.of(superAdminUser));
        when(passwordEncoder.matches(rawPassword, encodedPassword)).thenReturn(true);

        PlatformLoginRequest request = new PlatformLoginRequest("admin@platform.com", rawPassword);
        PlatformLoginResponse response = platformAuthService.login(request, "127.0.0.1", "Mozilla");

        assertThat(response.mfaRequired()).isTrue();
        assertThat(response.setupRequired()).isFalse();
        assertThat(response.tempToken()).isNotBlank();
    }

    @Test
    @DisplayName("Đăng nhập bước 1 thành công khi chưa bật 2FA -> yêu cầu setup 2FA")
    void testLogin_Success_2FaSetupRequired() {
        superAdminUser.setTwoFactorEnabled(false);
        superAdminUser.setTwoFactorSecret(null);

        when(userRepository.findByEmailAndRoleCode("admin@platform.com", "SUPER_ADMIN"))
                .thenReturn(Optional.of(superAdminUser));
        when(passwordEncoder.matches(rawPassword, encodedPassword)).thenReturn(true);

        PlatformLoginRequest request = new PlatformLoginRequest("admin@platform.com", rawPassword);
        PlatformLoginResponse response = platformAuthService.login(request, "127.0.0.1", "Mozilla");

        assertThat(response.mfaRequired()).isTrue();
        assertThat(response.setupRequired()).isTrue();
        assertThat(response.tempToken()).isNotBlank();
    }

    @Test
    @DisplayName("Đăng nhập thất bại do sai mật khẩu -> ném UnauthorizedException")
    void testLogin_WrongPassword() {
        when(userRepository.findByEmailAndRoleCode("admin@platform.com", "SUPER_ADMIN"))
                .thenReturn(Optional.of(superAdminUser));
        when(passwordEncoder.matches("WrongPass", encodedPassword)).thenReturn(false);

        PlatformLoginRequest request = new PlatformLoginRequest("admin@platform.com", "WrongPass");
        assertThatThrownBy(() -> platformAuthService.login(request, "127.0.0.1", "Mozilla"))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessageContaining("Invalid platform admin credentials");
    }

    @Test
    @DisplayName("Khởi tạo setup 2FA trả về secret và QR URI")
    void testSetup2Fa_Success() {
        when(userRepository.findByEmailAndRoleCode("admin@platform.com", "SUPER_ADMIN"))
                .thenReturn(Optional.of(superAdminUser));
        when(passwordEncoder.matches(rawPassword, encodedPassword)).thenReturn(true);

        PlatformLoginRequest loginReq = new PlatformLoginRequest("admin@platform.com", rawPassword);
        PlatformLoginResponse loginRes = platformAuthService.login(loginReq, "127.0.0.1", "Mozilla");

        when(userRepository.findById(superAdminUser.getId())).thenReturn(Optional.of(superAdminUser));
        when(totpService.generateSecret()).thenReturn("SECRETBASE32ABC123");
        when(totpService.generateQrCodeUri(eq("SECRETBASE32ABC123"), anyString(), anyString()))
                .thenReturn("otpauth://totp/BusinessPlatform:admin?secret=SECRETBASE32ABC123");

        Setup2FaResponse setupRes = platformAuthService.setup2Fa(new Setup2FaRequest(loginRes.tempToken()));
        assertThat(setupRes.secret()).isEqualTo("SECRETBASE32ABC123");
        assertThat(setupRes.qrCodeUri()).contains("otpauth://");
    }

    @Test
    @DisplayName("Xác thực 2FA bước 2 thành công -> cấp JWT RS256 token")
    void testVerify2Fa_Success() {
        when(userRepository.findByEmailAndRoleCode("admin@platform.com", "SUPER_ADMIN"))
                .thenReturn(Optional.of(superAdminUser));
        when(passwordEncoder.matches(rawPassword, encodedPassword)).thenReturn(true);

        PlatformLoginRequest loginReq = new PlatformLoginRequest("admin@platform.com", rawPassword);
        PlatformLoginResponse loginRes = platformAuthService.login(loginReq, "127.0.0.1", "Mozilla");

        when(userRepository.findById(superAdminUser.getId())).thenReturn(Optional.of(superAdminUser));
        when(totpService.verifyCode("JBSWY3DPEHPK3PXP", "123456")).thenReturn(true);
        when(jwtTokenService.generatePlatformAdminToken(superAdminUser)).thenReturn("mock.rs256.jwt.token");
        when(jwtTokenService.getExpirationSeconds()).thenReturn(28800L);

        PlatformAuthTokenResponse tokenRes = platformAuthService.verify2Fa(
                new Verify2FaRequest(loginRes.tempToken(), "123456"), "127.0.0.1", "Mozilla");

        assertThat(tokenRes.accessToken()).isEqualTo("mock.rs256.jwt.token");
        assertThat(tokenRes.tokenType()).isEqualTo("Bearer");
        assertThat(tokenRes.profile().role()).isEqualTo("SUPER_ADMIN");
        verify(platformAuditLogRepository).save(any());
    }

    @Test
    @DisplayName("Xác thực 2FA bước 2 sai mã -> ném UnauthorizedException")
    void testVerify2Fa_InvalidCode() {
        when(userRepository.findByEmailAndRoleCode("admin@platform.com", "SUPER_ADMIN"))
                .thenReturn(Optional.of(superAdminUser));
        when(passwordEncoder.matches(rawPassword, encodedPassword)).thenReturn(true);

        PlatformLoginRequest loginReq = new PlatformLoginRequest("admin@platform.com", rawPassword);
        PlatformLoginResponse loginRes = platformAuthService.login(loginReq, "127.0.0.1", "Mozilla");

        when(userRepository.findById(superAdminUser.getId())).thenReturn(Optional.of(superAdminUser));
        when(totpService.verifyCode("JBSWY3DPEHPK3PXP", "999999")).thenReturn(false);

        assertThatThrownBy(() -> platformAuthService.verify2Fa(
                new Verify2FaRequest(loginRes.tempToken(), "999999"), "127.0.0.1", "Mozilla"))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessageContaining("Invalid 2FA verification code");
    }
}

