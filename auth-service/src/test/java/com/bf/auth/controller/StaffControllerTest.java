package com.bf.auth.controller;

import com.bf.auth.dto.request.CreateStaffRequest;
import com.bf.auth.dto.request.StaffLoginRequest;
import com.bf.auth.dto.response.StaffLoginResponse;
import com.bf.auth.dto.response.StaffResponse;
import com.bf.auth.entity.enums.StaffRole;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.exception.GlobalExceptionHandler;
import com.bf.common.exception.UnauthorizedException;
import com.bf.auth.service.StaffService;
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

import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
class StaffControllerTest {

    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    @Mock
    private StaffService staffService;

    @InjectMocks
    private StaffController staffController;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        objectMapper.findAndRegisterModules();
        mockMvc = MockMvcBuilders.standaloneSetup(staffController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("US-02: POST /api/v1/auth/staffs should return 201 Created with valid PIN and X-Tenant-Id header")
    void createStaff_Success() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        CreateStaffRequest request = new CreateStaffRequest(
                "thungan1",
                "1234",
                "Nguyễn Thị Thu Ngân",
                StaffRole.CASHIER
        );

        StaffResponse response = new StaffResponse(
                userId,
                tenantId,
                "thungan1",
                "Nguyễn Thị Thu Ngân",
                "CASHIER",
                UserStatus.ACTIVE,
                Instant.now()
        );

        when(staffService.createStaff(eq(tenantId), any(CreateStaffRequest.class))).thenReturn(response);

        mockMvc.perform(post("/api/v1/auth/staffs")
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.username").value("thungan1"))
                .andExpect(jsonPath("$.data.roleCode").value("CASHIER"));
    }

    @Test
    @DisplayName("US-02: POST /api/v1/auth/staffs should return 400 Bad Request when X-Tenant-Id header is missing")
    void createStaff_MissingTenantHeader() throws Exception {
        CreateStaffRequest request = new CreateStaffRequest(
                "thungan1",
                "1234",
                "Nguyễn Thị Thu Ngân",
                StaffRole.CASHIER
        );

        mockMvc.perform(post("/api/v1/auth/staffs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("Required header 'X-Tenant-Id' is missing"));
    }

    @Test
    @DisplayName("US-02: POST /api/v1/auth/staffs should return 400 Bad Request when PIN is not 4 digits")
    void createStaff_InvalidPin() throws Exception {
        UUID tenantId = UUID.randomUUID();
        CreateStaffRequest request = new CreateStaffRequest(
                "thungan1",
                "123456", // 6 digits instead of 4
                "Nguyễn Thị Thu Ngân",
                StaffRole.CASHIER
        );

        mockMvc.perform(post("/api/v1/auth/staffs")
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errors.pin").exists());
    }

    @Test
    @DisplayName("US-02 [Staff Login]: POST /api/v1/auth/staffs/login should return 200 OK with valid credentials")
    void loginStaff_Success() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        StaffLoginRequest request = new StaffLoginRequest("thungan1", "1234");
        StaffLoginResponse response = new StaffLoginResponse(
                userId,
                tenantId,
                "thungan1",
                "Nguyễn Thị Thu Ngân",
                "CASHIER",
                UserStatus.ACTIVE,
                Instant.now(),
                "mock.rsa256.jwt.token",
                "Bearer",
                28800L
        );

        when(staffService.loginStaff(eq(tenantId), any(StaffLoginRequest.class))).thenReturn(response);

        mockMvc.perform(post("/api/v1/auth/staffs/login")
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.userId").value(userId.toString()))
                .andExpect(jsonPath("$.data.tenantId").value(tenantId.toString()))
                .andExpect(jsonPath("$.data.username").value("thungan1"))
                .andExpect(jsonPath("$.data.roleCode").value("CASHIER"))
                .andExpect(jsonPath("$.data.accessToken").value("mock.rsa256.jwt.token"))
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.data.expiresIn").value(28800));

    }

    @Test
    @DisplayName("US-02 [Staff Login]: POST /api/v1/auth/staffs/login should return 400 Bad Request when X-Tenant-Id is missing")
    void loginStaff_MissingTenantHeader() throws Exception {
        StaffLoginRequest request = new StaffLoginRequest("thungan1", "1234");

        mockMvc.perform(post("/api/v1/auth/staffs/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("Required header 'X-Tenant-Id' is missing"));
    }

    @Test
    @DisplayName("US-02 [Staff Login]: POST /api/v1/auth/staffs/login should return 400 Bad Request when PIN is not 4 digits")
    void loginStaff_InvalidPin() throws Exception {
        UUID tenantId = UUID.randomUUID();
        StaffLoginRequest request = new StaffLoginRequest("thungan1", "123"); // 3 digits

        mockMvc.perform(post("/api/v1/auth/staffs/login")
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errors.pin").exists());
    }

    @Test
    @DisplayName("US-02 [Staff Login]: POST /api/v1/auth/staffs/login should return 401 Unauthorized when credentials invalid")
    void loginStaff_Unauthorized() throws Exception {
        UUID tenantId = UUID.randomUUID();
        StaffLoginRequest request = new StaffLoginRequest("thungan1", "9999");

        when(staffService.loginStaff(eq(tenantId), any(StaffLoginRequest.class)))
                .thenThrow(new UnauthorizedException("Invalid username or PIN"));

        mockMvc.perform(post("/api/v1/auth/staffs/login")
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.message").value("Invalid username or PIN"));
    }
}
