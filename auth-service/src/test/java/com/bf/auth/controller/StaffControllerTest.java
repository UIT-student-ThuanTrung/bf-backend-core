package com.bf.auth.controller;

import com.bf.auth.dto.request.CreateStaffRequest;
import com.bf.auth.dto.request.StaffLoginRequest;
import com.bf.auth.dto.response.StaffLoginResponse;
import com.bf.auth.dto.response.StaffResponse;
import com.bf.auth.dto.response.StaffUnlockResponse;
import com.bf.auth.entity.enums.StaffRole;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.exception.GlobalExceptionHandler;
import com.bf.auth.service.StaffService;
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

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
    @DisplayName("US-02: GET /api/v1/auth/staffs should return 200 OK with staff list")
    void listStaffs_Success() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID branchId = UUID.randomUUID();

        StaffResponse response = new StaffResponse(
                userId,
                tenantId,
                "thuan_2006",
                "Nguyễn Văn Thuận",
                "CASHIER",
                UserStatus.ACTIVE,
                Instant.now(),
                branchId
        );

        when(staffService.listStaffs()).thenReturn(List.of(response));

        mockMvc.perform(get("/api/v1/auth/staffs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].username").value("thuan_2006"))
                .andExpect(jsonPath("$.data[0].roleCode").value("CASHIER"))
                .andExpect(jsonPath("$.data[0].branchId").value(branchId.toString()))
                .andExpect(jsonPath("$.data[0].pinLocked").value(false));
    }

    @Test
    @DisplayName("US-02: POST /api/v1/auth/staffs/{id}/unlock-login returns wasLocked flag")
    void unlockLogin_ReturnsLockState() throws Exception {
        UUID userId = UUID.randomUUID();
        when(staffService.unlockLogin(userId))
                .thenReturn(new StaffUnlockResponse(userId, false));

        mockMvc.perform(post("/api/v1/auth/staffs/{staffId}/unlock-login", userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.userId").value(userId.toString()))
                .andExpect(jsonPath("$.data.wasLocked").value(false))
                .andExpect(jsonPath("$.message").value("Staff login is not currently locked"));
    }

    @Test
    @DisplayName("US-02: POST /api/v1/auth/staffs should return 201 Created with valid request body")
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

        when(staffService.createStaff(any(CreateStaffRequest.class))).thenReturn(response);

        mockMvc.perform(post("/api/v1/auth/staffs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.username").value("thungan1"))
                .andExpect(jsonPath("$.data.roleCode").value("CASHIER"));
    }

    @Test
    @DisplayName("US-02: POST /api/v1/auth/staffs should return 400 Bad Request when PIN is not 4 digits")
    void createStaff_InvalidPin() throws Exception {
        CreateStaffRequest request = new CreateStaffRequest(
                "thungan1",
                "123456", // 6 digits instead of 4
                "Nguyễn Thị Thu Ngân",
                StaffRole.CASHIER
        );

        mockMvc.perform(post("/api/v1/auth/staffs")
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

        when(staffService.loginStaff(any(StaffLoginRequest.class))).thenReturn(response);

        mockMvc.perform(post("/api/v1/auth/staffs/login")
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
    @DisplayName("US-02 [Staff Login]: POST /api/v1/auth/staffs/login should return 400 Bad Request when PIN is not 4 digits")
    void loginStaff_InvalidPin() throws Exception {
        StaffLoginRequest request = new StaffLoginRequest("thungan1", "123"); // 3 digits

        mockMvc.perform(post("/api/v1/auth/staffs/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errors.pin").exists());
    }

    @Test
    @DisplayName("US-02 [Staff Login]: POST /api/v1/auth/staffs/login should return 401 Unauthorized when credentials invalid")
    void loginStaff_Unauthorized() throws Exception {
        StaffLoginRequest request = new StaffLoginRequest("thungan1", "9999");

        when(staffService.loginStaff(any(StaffLoginRequest.class)))
                .thenThrow(new UnauthorizedException("Invalid username or PIN"));

        mockMvc.perform(post("/api/v1/auth/staffs/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.message").value("Invalid username or PIN"));
    }
}
