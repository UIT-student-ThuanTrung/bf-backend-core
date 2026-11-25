package com.bf.auth.controller;

import com.bf.auth.dto.request.Enable2FaRequest;
import com.bf.auth.dto.request.PlatformLoginRequest;
import com.bf.auth.dto.request.Setup2FaRequest;
import com.bf.auth.dto.request.Verify2FaRequest;
import com.bf.auth.dto.response.AdminProfileResponse;
import com.bf.auth.dto.response.PlatformAuthTokenResponse;
import com.bf.auth.dto.response.PlatformLoginResponse;
import com.bf.auth.dto.response.Setup2FaResponse;
import com.bf.auth.exception.GlobalExceptionHandler;
import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.service.IdentityProofs;
import static org.assertj.core.api.Assertions.assertThat;
import com.bf.auth.service.PlatformAuthService;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.UnauthorizedException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;

@ExtendWith(MockitoExtension.class)
@DisplayName("WebMvc Test: PlatformAuthController")
class PlatformAuthControllerTest {

    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    @Mock
    private PlatformAuthService platformAuthService;

    @InjectMocks
    private PlatformAuthController platformAuthController;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(platformAuthController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        objectMapper = new ObjectMapper().findAndRegisterModules();
    }

    @Test
    @DisplayName("POST /api/v1/platform/auth/login thành công trả về tempToken")
    void testLogin_Success() throws Exception {
        PlatformLoginRequest request = new PlatformLoginRequest("admin@platform.com", "SecurePassword123@");
        PlatformLoginResponse response = new PlatformLoginResponse(
                true, false, "temp-token-uuid-1234", "Please enter 2FA code");

        when(platformAuthService.login(any(PlatformLoginRequest.class), any(), any()))
                .thenReturn(response);

        mockMvc.perform(post("/api/v1/platform/auth/login")
                        .header("User-Agent", "MockMvcClient/1.0")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.mfaRequired").value(true))
                .andExpect(jsonPath("$.data.setupRequired").value(false))
                .andExpect(jsonPath("$.data.tempToken").value("temp-token-uuid-1234"));

        verify(platformAuthService).login(any(PlatformLoginRequest.class), any(), any());
    }

    @Test
    @DisplayName("POST /api/v1/platform/auth/login validate thất bại khi thiếu email/password")
    void testLogin_ValidationError() throws Exception {
        PlatformLoginRequest request = new PlatformLoginRequest("", "");

        mockMvc.perform(post("/api/v1/platform/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /api/v1/platform/auth/2fa/setup thành công trả về secret & QR URI")
    void testSetup2Fa_Success() throws Exception {
        Setup2FaRequest request = new Setup2FaRequest("temp-token-uuid-1234");
        Setup2FaResponse response = new Setup2FaResponse(
                "JBSWY3DPEHPK3PXP", "otpauth://totp/BusinessPlatform:admin?secret=JBSWY3DPEHPK3PXP");

        when(platformAuthService.setup2Fa(any(Setup2FaRequest.class)))
                .thenReturn(response);

        mockMvc.perform(post("/api/v1/platform/auth/2fa/setup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.secret").value("JBSWY3DPEHPK3PXP"))
                .andExpect(jsonPath("$.data.qrCodeUri").isNotEmpty());

        verify(platformAuthService).setup2Fa(any(Setup2FaRequest.class));
    }

    @Test
    @DisplayName("POST /api/v1/platform/auth/verify-2fa thành công trả về accessToken JWT")
    void testVerify2Fa_Success() throws Exception {
        Verify2FaRequest request = new Verify2FaRequest("temp-token-uuid-1234", "123456");
        AdminProfileResponse profile = new AdminProfileResponse(
                UUID.randomUUID(), "superadmin", "admin@platform.com", "System Admin", "SUPER_ADMIN");
        PlatformAuthTokenResponse response = new PlatformAuthTokenResponse(
                "mock.jwt.token", "Bearer", 28800L, profile);

        when(platformAuthService.verify2Fa(any(Verify2FaRequest.class), any(), any()))
                .thenReturn(response);

        mockMvc.perform(post("/api/v1/platform/auth/verify-2fa")
                        .header("User-Agent", "MockMvcClient/1.0")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.accessToken").value("mock.jwt.token"))
                .andExpect(jsonPath("$.data.profile.role").value("SUPER_ADMIN"));

        verify(platformAuthService).verify2Fa(any(Verify2FaRequest.class), any(), any());
    }

    @Test
    @DisplayName("POST /api/v1/platform/auth/2fa/enable thành công trả về JWT token")
    void testEnable2Fa_Success() throws Exception {
        Enable2FaRequest request = new Enable2FaRequest("temp-token-uuid-1234", "123456");
        AdminProfileResponse profile = new AdminProfileResponse(
                UUID.randomUUID(), "superadmin", "admin@platform.com", "System Admin", "SUPER_ADMIN");
        PlatformAuthTokenResponse response = new PlatformAuthTokenResponse(
                "mock.jwt.token", "Bearer", 28800L, profile);

        when(platformAuthService.enable2Fa(any(Enable2FaRequest.class), any(), any()))
                .thenReturn(response);

        mockMvc.perform(post("/api/v1/platform/auth/2fa/enable")
                        .header("User-Agent", "MockMvcClient/1.0")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.accessToken").value("mock.jwt.token"));

        verify(platformAuthService).enable2Fa(any(Enable2FaRequest.class), any(), any());
    }

    @Test
    @DisplayName("POST /api/v1/platform/auth/login sai thông tin đăng nhập trả về 401 Unauthorized")
    void testLogin_InvalidCredentials_ReturnsUnauthorized() throws Exception {
        PlatformLoginRequest request = new PlatformLoginRequest("admin@platform.com", "WrongPassword123@");

        when(platformAuthService.login(any(PlatformLoginRequest.class), any(), any()))
                .thenThrow(new UnauthorizedException("Invalid email or password"));

        mockMvc.perform(post("/api/v1/platform/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("Invalid email or password"));
    }

    @Test
    @DisplayName("POST /api/v1/platform/auth/verify-2fa mã TOTP không hợp lệ trả về 400 Bad Request")
    void testVerify2Fa_InvalidTotpCode_ReturnsBadRequest() throws Exception {
        Verify2FaRequest request = new Verify2FaRequest("temp-token-uuid-1234", "999999");

        when(platformAuthService.verify2Fa(any(Verify2FaRequest.class), any(), any()))
                .thenThrow(new BadRequestException("Invalid or expired 2FA code"));

        mockMvc.perform(post("/api/v1/platform/auth/verify-2fa")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("Invalid or expired 2FA code"));
    }
    @Test
    void rateLimitResponseIncludesRetryHintAndRedactsTheChallenge() throws Exception {
        String proof=new IdentityProofs().issue();
        when(platformAuthService.verify2Fa(any(),any(),any()))
                .thenThrow(new IdentityOperationException(429,"MFA_ATTEMPTS_EXHAUSTED",17));
        var response=mockMvc.perform(post("/api/v1/platform/auth/verify-2fa")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new Verify2FaRequest(proof,"123456"))))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After","17"))
                .andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.errors.reason").value("MFA_ATTEMPTS_EXHAUSTED"))
                .andReturn();
        assertThat(response.getResponse().getContentAsString().contains(proof)).isFalse();
    }
}
