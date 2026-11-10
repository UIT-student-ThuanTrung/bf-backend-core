package com.bf.auth.controller;

import com.bf.auth.dto.response.PageResponse;
import com.bf.auth.dto.response.PlatformAuditLogResponse;
import com.bf.auth.entity.enums.AuditAction;
import com.bf.auth.exception.GlobalExceptionHandler;
import com.bf.auth.service.PlatformAuditLogService;
import com.bf.common.exception.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
@DisplayName("WebMvc Test: PlatformAuditLogController")
class PlatformAuditLogControllerTest {

    private MockMvc mockMvc;

    @Mock
    private PlatformAuditLogService platformAuditLogService;

    @InjectMocks
    private PlatformAuditLogController platformAuditLogController;

    private UUID adminId;
    private UUID tenantId;
    private UUID logId;
    private Authentication auth;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(platformAuditLogController)
                .setCustomArgumentResolvers(new PageableHandlerMethodArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        adminId = UUID.randomUUID();
        tenantId = UUID.randomUUID();
        logId = UUID.randomUUID();
        auth = new UsernamePasswordAuthenticationToken(
                adminId.toString(),
                null,
                List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))
        );
    }

    @Test
    @DisplayName("GET /api/v1/platform/audit-logs: Tra cứu nhật ký kiểm toán toàn nền tảng thành công")
    void searchAuditLogs_Success() throws Exception {
        PlatformAuditLogResponse logResponse = new PlatformAuditLogResponse(
                logId, adminId, "superadmin", AuditAction.TENANT_LOCK,
                tenantId, "trasuatac", "Trà Sữa Tắc Platform",
                Map.of("previousStatus", "ACTIVE", "newStatus", "SUSPENDED"),
                "Khóa do vi phạm điều khoản", "127.0.0.1", "AdminPortal/2.0", Instant.now()
        );
        PageResponse<PlatformAuditLogResponse> pageResponse = new PageResponse<>(
                List.of(logResponse), 0, 20, 1, 1, true, true
        );

        when(platformAuditLogService.searchAuditLogs(
                eq(AuditAction.TENANT_LOCK), eq(tenantId), eq(adminId), any(), any(), any(Pageable.class)
        )).thenReturn(pageResponse);

        mockMvc.perform(get("/api/v1/platform/audit-logs")
                        .principal(auth)
                        .param("action", "TENANT_LOCK")
                        .param("targetTenantId", tenantId.toString())
                        .param("adminId", adminId.toString())
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.content[0].id").value(logId.toString()))
                .andExpect(jsonPath("$.data.content[0].action").value("TENANT_LOCK"))
                .andExpect(jsonPath("$.data.content[0].targetTenantCode").value("trasuatac"))
                .andExpect(jsonPath("$.data.totalElements").value(1));
    }

    @Test
    @DisplayName("GET /api/v1/platform/audit-logs/{id}: Xem chi tiết một bản ghi nhật ký kiểm toán thành công")
    void getAuditLogDetail_Success() throws Exception {
        PlatformAuditLogResponse logResponse = new PlatformAuditLogResponse(
                logId, adminId, "superadmin", AuditAction.CHANGE_SUBSCRIPTION_PLAN,
                tenantId, "trasuatac", "Trà Sữa Tắc Platform",
                Map.of("previousPlan", "STARTER", "newPlan", "ENTERPRISE"),
                "Nâng cấp gói doanh nghiệp", "127.0.0.1", "AdminPortal/2.0", Instant.now()
        );

        when(platformAuditLogService.getAuditLogDetail(logId)).thenReturn(logResponse);

        mockMvc.perform(get("/api/v1/platform/audit-logs/{id}", logId)
                        .principal(auth)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.id").value(logId.toString()))
                .andExpect(jsonPath("$.data.action").value("CHANGE_SUBSCRIPTION_PLAN"))
                .andExpect(jsonPath("$.data.reason").value("Nâng cấp gói doanh nghiệp"));
    }

    @Test
    @DisplayName("GET /api/v1/platform/audit-logs/{id}: Trả về 404 khi nhật ký không tồn tại")
    void getAuditLogDetail_NotFound_Returns404() throws Exception {
        when(platformAuditLogService.getAuditLogDetail(logId))
                .thenThrow(new ResourceNotFoundException("Platform audit log not found with id: " + logId));

        mockMvc.perform(get("/api/v1/platform/audit-logs/{id}", logId)
                        .principal(auth)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false));
    }
}

