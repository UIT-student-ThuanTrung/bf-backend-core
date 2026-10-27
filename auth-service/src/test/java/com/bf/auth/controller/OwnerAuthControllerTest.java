package com.bf.auth.controller;

import com.bf.auth.dto.request.ForgotPasswordRequest;
import com.bf.auth.dto.request.OwnerLoginRequest;
import com.bf.auth.dto.request.ResetPasswordRequest;
import com.bf.auth.dto.request.SwitchTenantRequest;
import com.bf.auth.dto.response.OwnerLoginResponse;
import com.bf.auth.dto.response.SwitchTenantResponse;
import com.bf.auth.dto.response.TenantSummaryResponse;
import com.bf.auth.dto.response.UserSummaryResponse;
import com.bf.auth.dto.response.ValidateResetTokenResponse;
import com.bf.auth.exception.GlobalExceptionHandler;
import com.bf.auth.service.OwnerAuthService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
@DisplayName("WebMvc Test: OwnerAuthController")
class OwnerAuthControllerTest {

    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    @Mock
    private OwnerAuthService ownerAuthService;

    @InjectMocks
    private OwnerAuthController ownerAuthController;

    private UUID ownerId;
    private UUID tenantId;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().findAndRegisterModules();
        mockMvc = MockMvcBuilders.standaloneSetup(ownerAuthController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        ownerId = UUID.randomUUID();
        tenantId = UUID.randomUUID();
    }

    @Test
    @DisplayName("POST /api/v1/auth/login: Thành công -> Trả về 200 OK kèm token và thông tin cửa hàng")
    void testLogin_Success() throws Exception {
        OwnerLoginRequest request = new OwnerLoginRequest("owner@trasuatac.com", "SecurePassword123@", null);

        UserSummaryResponse userSummary = new UserSummaryResponse(
                ownerId, "owner@trasuatac.com", "Chủ Quán Tắc", "OWNER", "ACTIVE"
        );
        TenantSummaryResponse tenantSummary = new TenantSummaryResponse(
                tenantId, "trasuatac-cn1", "Trà Sữa Tắc", "ACTIVE"
        );
        OwnerLoginResponse response = new OwnerLoginResponse(
                "mock-jwt-token", "Bearer", 28800L, userSummary, tenantSummary, List.of(tenantSummary)
        );

        when(ownerAuthService.login(any(OwnerLoginRequest.class))).thenReturn(response);

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("Authenticated successfully"))
                .andExpect(jsonPath("$.data.accessToken").value("mock-jwt-token"))
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.data.user.email").value("owner@trasuatac.com"))
                .andExpect(jsonPath("$.data.currentTenant.tenantCode").value("trasuatac-cn1"));
    }

    @Test
    @DisplayName("POST /api/v1/auth/login: Email sai định dạng -> Trả về 400 Bad Request")
    void testLogin_InvalidEmail_Returns400() throws Exception {
        OwnerLoginRequest request = new OwnerLoginRequest("not-an-email", "Password123@", null);

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("POST /api/v1/auth/login: Mật khẩu rỗng -> Trả về 400 Bad Request")
    void testLogin_BlankPassword_Returns400() throws Exception {
        OwnerLoginRequest request = new OwnerLoginRequest("owner@example.com", "   ", null);

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("POST /api/v1/auth/switch-tenant: Thành công -> Trả về 200 OK kèm token mới")
    void testSwitchTenant_Success() throws Exception {
        SwitchTenantRequest request = new SwitchTenantRequest(tenantId);
        TenantSummaryResponse tenantSummary = new TenantSummaryResponse(
                tenantId, "trasuatac-cn2", "Trà Sữa Tắc Chi Nhánh 2", "ACTIVE"
        );
        SwitchTenantResponse response = new SwitchTenantResponse("new-jwt-token", "Bearer", 28800L, tenantSummary);

        Authentication auth = new UsernamePasswordAuthenticationToken(
                ownerId.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_OWNER"))
        );

        when(ownerAuthService.switchTenant(eq(ownerId), any(SwitchTenantRequest.class))).thenReturn(response);

        mockMvc.perform(post("/api/v1/auth/switch-tenant")
                        .principal(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.accessToken").value("new-jwt-token"))
                .andExpect(jsonPath("$.data.currentTenant.tenantCode").value("trasuatac-cn2"));
    }

    @Test
    @DisplayName("POST /api/v1/auth/switch-tenant: Thiếu tenantId -> Trả về 400 Bad Request")
    void testSwitchTenant_MissingTenantId_Returns400() throws Exception {
        SwitchTenantRequest request = new SwitchTenantRequest(null);

        Authentication auth = new UsernamePasswordAuthenticationToken(
                ownerId.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_OWNER"))
        );

        mockMvc.perform(post("/api/v1/auth/switch-tenant")
                        .principal(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("POST /api/v1/auth/forgot-password: Thành công -> Trả về 200 OK")
    void testForgotPassword_Success() throws Exception {
        ForgotPasswordRequest request = new ForgotPasswordRequest("owner@trasuatac.com");

        mockMvc.perform(post("/api/v1/auth/forgot-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value(containsString("reset link")));

        verify(ownerAuthService).forgotPassword(any(ForgotPasswordRequest.class));
    }

    @Test
    @DisplayName("POST /api/v1/auth/reset-password: Mật khẩu mới hợp lệ -> Trả về 200 OK")
    void testResetPassword_Success() throws Exception {
        ResetPasswordRequest request = new ResetPasswordRequest("valid-token-xyz", "StrongPassword123@");

        mockMvc.perform(post("/api/v1/auth/reset-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value(containsString("reset successfully")));

        verify(ownerAuthService).resetPassword(any(ResetPasswordRequest.class));
    }

    @Test
    @DisplayName("POST /api/v1/auth/reset-password: Mật khẩu quá yếu -> Trả về 400 Bad Request")
    void testResetPassword_WeakPassword_Returns400() throws Exception {
        // Mật khẩu không có chữ hoa, không có số, không có ký tự đặc biệt
        ResetPasswordRequest request = new ResetPasswordRequest("valid-token-xyz", "weak");

        mockMvc.perform(post("/api/v1/auth/reset-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("GET /api/v1/auth/reset-password/validate: Trả về kết quả hợp lệ")
    void testValidateResetToken_Success() throws Exception {
        ValidateResetTokenResponse response = new ValidateResetTokenResponse(true, "Reset token is valid");
        when(ownerAuthService.validateResetToken("valid-token-123")).thenReturn(response);

        mockMvc.perform(get("/api/v1/auth/reset-password/validate")
                        .param("token", "valid-token-123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.valid").value(true));
    }
}
