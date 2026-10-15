package com.bf.auth.controller;

import com.bf.auth.dto.request.ResolveTenantRequest;
import com.bf.auth.dto.response.TenantInfoResponse;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.common.exception.BadRequestException;
import com.bf.auth.exception.GlobalExceptionHandler;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.auth.service.TenantResolutionService;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
class TenantResolutionControllerTest {

    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    @Mock
    private TenantResolutionService tenantResolutionService;

    @InjectMocks
    private TenantResolutionController tenantResolutionController;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        objectMapper.findAndRegisterModules();
        mockMvc = MockMvcBuilders.standaloneSetup(tenantResolutionController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("US-03: POST /api/v1/auth/tenants/resolve should return 200 OK when store is active")
    void resolveTenant_Success() throws Exception {
        ResolveTenantRequest request = new ResolveTenantRequest("trasuatac");
        TenantInfoResponse response = new TenantInfoResponse(
                UUID.randomUUID(),
                "trasuatac",
                "Trà Sữa Tắc 1986",
                TenantStatus.ACTIVE,
                Instant.now()
        );

        when(tenantResolutionService.resolveTenant(any(ResolveTenantRequest.class))).thenReturn(response);

        mockMvc.perform(post("/api/v1/auth/tenants/resolve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.tenantCode").value("trasuatac"))
                .andExpect(jsonPath("$.data.tenantName").value("Trà Sữa Tắc 1986"))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));
    }

    @Test
    @DisplayName("US-03: POST /api/v1/auth/tenants/resolve should return 404 Not Found when store does not exist")
    void resolveTenant_NotFound() throws Exception {
        ResolveTenantRequest request = new ResolveTenantRequest("unknown-store");

        when(tenantResolutionService.resolveTenant(any(ResolveTenantRequest.class)))
                .thenThrow(new ResourceNotFoundException("Store not found with code: unknown-store"));

        mockMvc.perform(post("/api/v1/auth/tenants/resolve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("Store not found with code: unknown-store"));
    }

    @Test
    @DisplayName("US-03: POST /api/v1/auth/tenants/resolve should return 400 Bad Request when store is inactive")
    void resolveTenant_InactiveStore() throws Exception {
        ResolveTenantRequest request = new ResolveTenantRequest("trasuatac");

        when(tenantResolutionService.resolveTenant(any(ResolveTenantRequest.class)))
                .thenThrow(new BadRequestException("Store 'Trà Sữa Tắc 1986' is temporarily inactive or suspended"));

        mockMvc.perform(post("/api/v1/auth/tenants/resolve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("Store 'Trà Sữa Tắc 1986' is temporarily inactive or suspended"));
    }

    @Test
    @DisplayName("US-03: POST /api/v1/auth/tenants/resolve should return 400 Bad Request when tenantCode has invalid characters")
    void resolveTenant_InvalidFormat() throws Exception {
        ResolveTenantRequest request = new ResolveTenantRequest("TraSuaTac_@#!");

        mockMvc.perform(post("/api/v1/auth/tenants/resolve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errors.tenantCode").exists());
    }
}
