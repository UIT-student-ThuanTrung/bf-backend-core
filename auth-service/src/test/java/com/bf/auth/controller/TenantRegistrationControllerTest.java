package com.bf.auth.controller;

import com.bf.auth.dto.request.CreateStoreRequest;
import com.bf.auth.dto.request.RegisterAccountRequest;
import com.bf.auth.dto.response.CreateStoreResponse;
import com.bf.auth.dto.response.RegisterAccountResponse;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.exception.GlobalExceptionHandler;
import com.bf.auth.service.TenantRegistrationService;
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
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

@ExtendWith(MockitoExtension.class)
class TenantRegistrationControllerTest {

    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    @Mock
    private TenantRegistrationService tenantRegistrationService;

    @InjectMocks
    private TenantRegistrationController tenantRegistrationController;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        objectMapper.findAndRegisterModules();
        mockMvc = MockMvcBuilders.standaloneSetup(tenantRegistrationController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("US-01 Step 1: POST /account should return 201 Created when request is valid")
    void registerAccount_Success() throws Exception {
        RegisterAccountRequest request = new RegisterAccountRequest(
                "Nguyễn Văn A",
                "0901234567",
                "owner@trasuatac.com"
        );

        RegisterAccountResponse response = new RegisterAccountResponse(
                UUID.randomUUID(),
                "Nguyễn Văn A",
                "0901234567",
                "owner@trasuatac.com",
                UserStatus.PENDING_STORE,
                Instant.now()
        );

        when(tenantRegistrationService.registerAccount(any(RegisterAccountRequest.class))).thenReturn(response);

        mockMvc.perform(post("/api/v1/auth/registration/account")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.email").value("owner@trasuatac.com"))
                .andExpect(jsonPath("$.data.status").value("PENDING_STORE"));
    }

    @Test
    @DisplayName("US-01 Step 1: POST /account should return 400 Bad Request when email is invalid")
    void registerAccount_InvalidEmail() throws Exception {
        RegisterAccountRequest request = new RegisterAccountRequest(
                "Nguyễn Văn A",
                "0901234567",
                "invalid-email-format"
        );

        mockMvc.perform(post("/api/v1/auth/registration/account")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errors.email").exists());
    }

    @Test
    @DisplayName("US-01 Step 2: POST /store should return 201 Created when request is valid")
    void createStore_Success() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();

        CreateStoreRequest request = new CreateStoreRequest(
                userId,
                "Trà Sữa Tắc 1986",
                "trasuatac",
                "secretpassword"
        );

        CreateStoreResponse response = new CreateStoreResponse(
                tenantId,
                "trasuatac",
                "Trà Sữa Tắc 1986",
                TenantStatus.ACTIVE,
                userId,
                "owner@trasuatac.com",
                "owner@trasuatac.com",
                "Nguyễn Văn A",
                "OWNER",
                UserStatus.ACTIVE,
                Instant.now()
        );

        when(tenantRegistrationService.createStore(any(CreateStoreRequest.class), any())).thenReturn(response);

        mockMvc.perform(post("/api/v1/auth/registration/store").header("X-Registration-Proof", "fixture-proof")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.tenantCode").value("trasuatac"))
                .andExpect(jsonPath("$.data.ownerId").value(userId.toString()));
    }

    @Test
    @DisplayName("US-01 Step 2: POST /store should return 400 Bad Request when tenantCode has invalid characters")
    void createStore_InvalidTenantCode() throws Exception {
        CreateStoreRequest request = new CreateStoreRequest(
                UUID.randomUUID(),
                "Trà Sữa Tắc 1986",
                "Tra Sua Tac Có Dấu!",
                "secretpassword"
        );

        mockMvc.perform(post("/api/v1/auth/registration/store").header("X-Registration-Proof", "fixture-proof")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errors.tenantCode").exists());
    }
}
