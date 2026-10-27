package com.bf.auth.controller;

import com.bf.auth.dto.request.ChangePlanRequest;
import com.bf.auth.dto.request.SupportAccessRequest;
import com.bf.auth.dto.request.UpdateTenantStatusRequest;
import com.bf.auth.dto.response.PageResponse;
import com.bf.auth.dto.response.PlatformAuditLogResponse;
import com.bf.auth.dto.response.SupportAccessResponse;
import com.bf.auth.dto.response.TenantDetailPlatformResponse;
import com.bf.auth.dto.response.TenantMetricsResponse;
import com.bf.auth.dto.response.TenantPlatformSummaryResponse;
import com.bf.auth.dto.response.TenantSupportAccessLogResponse;
import com.bf.auth.entity.enums.AuditAction;
import com.bf.auth.entity.enums.SubscriptionPlan;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.exception.GlobalExceptionHandler;
import com.bf.auth.service.PlatformAuditLogService;
import com.bf.auth.service.PlatformSupportAccessService;
import com.bf.auth.service.PlatformTenantService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
@DisplayName("WebMvc Test: PlatformTenantController")
class PlatformTenantControllerTest {

    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    @Mock
    private PlatformTenantService platformTenantService;

    @Mock
    private PlatformSupportAccessService platformSupportAccessService;

    @Mock
    private PlatformAuditLogService platformAuditLogService;

    @InjectMocks
    private PlatformTenantController platformTenantController;

    private UUID adminId;
    private UUID tenantId;
    private Authentication auth;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().findAndRegisterModules();
        mockMvc = MockMvcBuilders.standaloneSetup(platformTenantController)
                .setCustomArgumentResolvers(new PageableHandlerMethodArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        adminId = UUID.randomUUID();
        tenantId = UUID.randomUUID();
        auth = new UsernamePasswordAuthenticationToken(
                adminId.toString(),
                null,
                List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))
        );
    }

    @Test
    @DisplayName("GET /api/v1/platform/tenants: Trả về danh sách phân trang thành công")
    void getTenants_Success() throws Exception {
        TenantPlatformSummaryResponse summary = new TenantPlatformSummaryResponse(
                tenantId, "store01", "Cửa hàng số 1", TenantStatus.ACTIVE,
                SubscriptionPlan.GROWTH, Instant.now().plusSeconds(86400 * 30),
                null, null, Instant.now(),
                UUID.randomUUID(), "Chủ Gian Hàng", "0901234567", "owner@store.vn"
        );
        Page<TenantPlatformSummaryResponse> page = new PageImpl<>(List.of(summary), PageRequest.of(0, 10), 1);

        when(platformTenantService.getTenants(any(), any(), any(), any(Pageable.class))).thenReturn(page);

        mockMvc.perform(get("/api/v1/platform/tenants")
                        .principal(auth)
                        .param("search", "store01")
                        .param("status", "ACTIVE")
                        .param("plan", "GROWTH")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.content[0].tenantCode").value("store01"))
                .andExpect(jsonPath("$.data.content[0].subscriptionPlan").value("GROWTH"))
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.pageNumber").value(0));
    }

    @Test
    @DisplayName("GET /api/v1/platform/tenants/metrics: Trả về thống kê chỉ số gian hàng thành công")
    void getTenantMetrics_Success() throws Exception {
        TenantMetricsResponse metrics = new TenantMetricsResponse(
                120L, 100L, 15L, 5L, Map.of("STARTER", 60L, "GROWTH", 40L)
        );

        when(platformTenantService.getTenantMetrics()).thenReturn(metrics);

        mockMvc.perform(get("/api/v1/platform/tenants/metrics")
                        .principal(auth)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.totalTenants").value(120))
                .andExpect(jsonPath("$.data.activeTenants").value(100))
                .andExpect(jsonPath("$.data.suspendedTenants").value(15))
                .andExpect(jsonPath("$.data.inactiveTenants").value(5));
    }

    @Test
    @DisplayName("GET /api/v1/platform/tenants/{tenantId}: Xem chi tiết gian hàng thành công")
    void getTenantDetail_Success() throws Exception {
        TenantDetailPlatformResponse detail = new TenantDetailPlatformResponse(
                tenantId, "store01", "Cửa hàng số 1", TenantStatus.ACTIVE,
                SubscriptionPlan.STARTER, Instant.now().plusSeconds(86400 * 30),
                null, null, Instant.now(),
                UUID.randomUUID(), "Chủ Gian Hàng", "0901234567", "owner@store.vn", "owner01", false
        );

        when(platformTenantService.getTenantDetail(tenantId)).thenReturn(detail);

        mockMvc.perform(get("/api/v1/platform/tenants/{tenantId}", tenantId)
                        .principal(auth)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.id").value(tenantId.toString()))
                .andExpect(jsonPath("$.data.tenantCode").value("store01"))
                .andExpect(jsonPath("$.data.hasActiveSupportSession").value(false));
    }

    @Test
    @DisplayName("PUT /api/v1/platform/tenants/{tenantId}/status: Khóa gian hàng thành công")
    void updateTenantStatus_Success() throws Exception {
        UpdateTenantStatusRequest request = new UpdateTenantStatusRequest(TenantStatus.SUSPENDED, "Vi phạm điều khoản dịch vụ");
        TenantPlatformSummaryResponse response = new TenantPlatformSummaryResponse(
                tenantId, "store01", "Cửa hàng số 1", TenantStatus.SUSPENDED,
                SubscriptionPlan.STARTER, null,
                "Vi phạm điều khoản dịch vụ", Instant.now(), Instant.now(),
                UUID.randomUUID(), "Chủ Gian Hàng", "0901234567", "owner@store.vn"
        );

        when(platformTenantService.updateTenantStatus(eq(tenantId), any(UpdateTenantStatusRequest.class), eq(adminId), anyString(), anyString()))
                .thenReturn(response);

        mockMvc.perform(put("/api/v1/platform/tenants/{tenantId}/status", tenantId)
                        .principal(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request))
                        .header("User-Agent", "AdminPortal/2.0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.status").value("SUSPENDED"))
                .andExpect(jsonPath("$.message").value("Tenant locked successfully"));
    }

    @Test
    @DisplayName("PUT /api/v1/platform/tenants/{tenantId}/subscription: Thay đổi gói cước thành công")
    void updateSubscriptionPlan_Success() throws Exception {
        Instant expiry = Instant.now().plusSeconds(86400 * 365);
        ChangePlanRequest request = new ChangePlanRequest(SubscriptionPlan.ENTERPRISE, expiry, "Nâng cấp gói doanh nghiệp");
        TenantPlatformSummaryResponse response = new TenantPlatformSummaryResponse(
                tenantId, "store01", "Cửa hàng số 1", TenantStatus.ACTIVE,
                SubscriptionPlan.ENTERPRISE, expiry,
                null, null, Instant.now(),
                UUID.randomUUID(), "Chủ Gian Hàng", "0901234567", "owner@store.vn"
        );

        when(platformTenantService.updateSubscriptionPlan(eq(tenantId), any(ChangePlanRequest.class), eq(adminId), anyString(), anyString()))
                .thenReturn(response);

        mockMvc.perform(put("/api/v1/platform/tenants/{tenantId}/subscription", tenantId)
                        .principal(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request))
                        .header("User-Agent", "AdminPortal/2.0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.subscriptionPlan").value("ENTERPRISE"))
                .andExpect(jsonPath("$.message").value("Subscription plan updated successfully"));
    }

    @Test
    @DisplayName("PUT /api/v1/platform/tenants/{tenantId}/status: Báo lỗi 400 khi status rỗng")
    void updateTenantStatus_NullStatus_Returns400() throws Exception {
        UpdateTenantStatusRequest request = new UpdateTenantStatusRequest(null, "Lý do");

        mockMvc.perform(put("/api/v1/platform/tenants/{tenantId}/status", tenantId)
                        .principal(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    @DisplayName("POST /api/v1/platform/tenants/{tenantId}/support-access: Cấp quyền truy cập hỗ trợ thành công (201 Created)")
    void grantSupportAccess_Success() throws Exception {
        SupportAccessRequest request = new SupportAccessRequest(
                "TICKET-9981", "Kiểm tra lỗi dữ liệu", 30, "TERMS_OF_SERVICE_SECTION_8_2", true
        );
        UUID sessionId = UUID.randomUUID();
        SupportAccessResponse response = new SupportAccessResponse(
                sessionId, tenantId, "store01", "TICKET-9981", "Kiểm tra lỗi dữ liệu",
                "TERMS_OF_SERVICE_SECTION_8_2", Instant.now().plusSeconds(1800),
                "mock-support-jwt-token", "Bearer", 1800L
        );

        when(platformSupportAccessService.grantSupportAccess(eq(tenantId), any(SupportAccessRequest.class), eq(adminId), anyString(), anyString()))
                .thenReturn(response);

        mockMvc.perform(post("/api/v1/platform/tenants/{tenantId}/support-access", tenantId)
                        .principal(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request))
                        .header("User-Agent", "AdminPortal/2.0"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.sessionId").value(sessionId.toString()))
                .andExpect(jsonPath("$.data.accessToken").value("mock-support-jwt-token"))
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.data.expiresInSeconds").value(1800));
    }

    @Test
    @DisplayName("GET /api/v1/platform/tenants/{tenantId}/support-sessions: Tra cứu lịch sử phiên hỗ trợ thành công")
    void getSupportSessions_Success() throws Exception {
        TenantSupportAccessLogResponse sessionLog = new TenantSupportAccessLogResponse(
                UUID.randomUUID(), tenantId, adminId, "superadmin", "TICKET-9981",
                "Kiểm tra lỗi", "TERMS_OF_SERVICE", Instant.now().plusSeconds(1800), null, Instant.now(), true
        );
        PageResponse<TenantSupportAccessLogResponse> pageResponse = new PageResponse<>(
                List.of(sessionLog), 0, 20, 1, 1, true, true
        );

        when(platformSupportAccessService.getSupportSessions(eq(tenantId), any(Pageable.class))).thenReturn(pageResponse);

        mockMvc.perform(get("/api/v1/platform/tenants/{tenantId}/support-sessions", tenantId)
                        .principal(auth)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.content[0].ticketNumber").value("TICKET-9981"))
                .andExpect(jsonPath("$.data.content[0].isActive").value(true));
    }

    @Test
    @DisplayName("DELETE /api/v1/platform/tenants/{tenantId}/support-sessions/{sessionId}: Thu hồi phiên hỗ trợ thành công")
    void revokeSupportAccess_Success() throws Exception {
        UUID sessionId = UUID.randomUUID();

        mockMvc.perform(delete("/api/v1/platform/tenants/{tenantId}/support-sessions/{sessionId}", tenantId, sessionId)
                        .principal(auth)
                        .header("User-Agent", "AdminPortal/2.0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("Support access session revoked successfully"));

        verify(platformSupportAccessService).revokeSupportAccess(eq(sessionId), eq(adminId), anyString(), anyString());
    }

    @Test
    @DisplayName("GET /api/v1/platform/tenants/{tenantId}/audit-logs: Tra cứu lịch sử kiểm toán của gian hàng thành công")
    void getTenantAuditLogs_Success() throws Exception {
        PlatformAuditLogResponse auditLog = new PlatformAuditLogResponse(
                UUID.randomUUID(), adminId, "superadmin", AuditAction.TENANT_LOCK,
                tenantId, "store01", "Cửa hàng số 1",
                Map.of("previousStatus", "ACTIVE", "newStatus", "SUSPENDED"),
                "Vi phạm chính sách thanh toán", "127.0.0.1", "AdminPortal/2.0", Instant.now()
        );
        PageResponse<PlatformAuditLogResponse> pageResponse = new PageResponse<>(
                List.of(auditLog), 0, 20, 1, 1, true, true
        );

        when(platformAuditLogService.getTenantAuditTrail(eq(tenantId), any(Pageable.class))).thenReturn(pageResponse);

        mockMvc.perform(get("/api/v1/platform/tenants/{tenantId}/audit-logs", tenantId)
                        .principal(auth)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.content[0].action").value("TENANT_LOCK"))
                .andExpect(jsonPath("$.data.content[0].targetTenantCode").value("store01"))
                .andExpect(jsonPath("$.data.content[0].reason").value("Vi phạm chính sách thanh toán"));
    }
}

