package com.bf.auth.security;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bf.auth.config.RsaKeyProvider;
import com.bf.auth.dto.response.PageResponse;
import com.bf.auth.dto.response.PlatformAuditLogResponse;
import com.bf.auth.dto.response.TenantPlatformSummaryResponse;
import com.bf.auth.entity.enums.SubscriptionPlan;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.exception.RevocationOperationException;
import com.bf.auth.service.AccessVerificationService;
import com.bf.auth.service.PlatformAuditLogService;
import com.bf.auth.service.PlatformAuthService;
import com.bf.auth.service.PlatformSupportAccessService;
import com.bf.auth.service.PlatformTenantService;
import com.bf.common.security.InternalAuthFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageImpl;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@SpringBootTest
@ActiveProfiles("test")
@DisplayName("Security Integration Test: Xác thực và Phân quyền Platform API (US-58)")
class PlatformSecurityIntegrationTest {

    private static final String INTERNAL_SECRET = "bf-internal-secret-token-2026";

    private final Set<String> issued = ConcurrentHashMap.newKeySet();
    private MockMvc mockMvc;
    private final UUID actor = UUID.randomUUID();
    @Autowired private RsaKeyProvider signingKeys;
    @MockitoBean private AccessVerificationService authority;

    private String bearer(String role) throws Exception {
        var claims =
                new JWTClaimsSet.Builder()
                        .issuer("bf-auth-service")
                        .subject(actor.toString())
                        .jwtID(UUID.randomUUID().toString())
                        .issueTime(Date.from(Instant.now()))
                        .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                        .claim("role", role)
                        .claim("access_version", 1L)
                        .claim("security_revision", 0L);
        if ("SUPER_ADMIN".equals(role)) {
            claims.claim("is_platform_admin", true).claim("access_profile", "ADMIN");
        } else {
            claims.claim("tenant_id", UUID.randomUUID().toString())
                    .claim("tenant_revision", 0L)
                    .claim("access_profile", "STAFF");
        }
        var token = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims.build());
        token.sign(new RSASSASigner(signingKeys.getPrivateKey()));
        issued.add(token.serialize());
        return "Bearer " + token.serialize();
    }

    @Autowired private WebApplicationContext context;

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @MockitoBean private PlatformTenantService platformTenantService;

    @MockitoBean private PlatformSupportAccessService platformSupportAccessService;

    @MockitoBean private PlatformAuditLogService platformAuditLogService;

    @MockitoBean private PlatformAuthService platformAuthService;

    private final String auditDetail = "/api/v1/platform/audit-logs/" + UUID.randomUUID();

    @BeforeEach
    void setUp() {
        // Real filters, RSA and RBAC remain active. PostgreSQL authority has its own
        // actual-provider suite; this double binds each decision to the exact request.
        when(authority.verify(anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(
                        call -> {
                            String token = call.getArgument(0),
                                    method = call.getArgument(1),
                                    path = call.getArgument(2),
                                    profile = call.getArgument(3);
                            if (!issued.contains(token)
                                    || !"GET".equals(method)
                                    || !Set.of(
                                                    "/api/v1/platform/tenants",
                                                    "/api/v1/platform/audit-logs",
                                                    auditDetail)
                                            .contains(path)
                                    || !"AUTH".equals(profile)) {
                                throw new RevocationOperationException(401);
                            }
                            return new AccessVerificationService.Decision(
                                    AccessVerificationService.digest(token),
                                    AccessVerificationService.digest(
                                            method + "\n" + path + "\n" + profile),
                                    1000);
                        });
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    @DisplayName(
            "Security 1: Chặn request chưa xác thực gọi GET /api/v1/platform/tenants -> HTTP 401"
                + " Unauthorized")
    void getTenants_Unauthenticated_Returns401() throws Exception {
        mockMvc.perform(get("/api/v1/platform/tenants").contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    @DisplayName(
            "Security 2: Chặn request giả mạo header nội bộ khi sai X-Internal-Secret -> HTTP 401"
                + " Unauthorized")
    void getTenants_InvalidInternalSecret_Returns401() throws Exception {
        mockMvc.perform(
                        get("/api/v1/platform/tenants")
                                .header(InternalAuthFilter.USER_ID_HEADER, actor.toString())
                                .header(InternalAuthFilter.USER_ROLE_HEADER, "SUPER_ADMIN")
                                .header("Authorization", bearer("SUPER_ADMIN"))
                                .header(
                                        InternalAuthFilter.INTERNAL_SECRET_HEADER,
                                        "forged-secret-key")
                                .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value(containsString("internal gateway secret")));
    }

    @Test
    @DisplayName(
            "Security 3: Chặn người dùng có role OWNER gọi /api/v1/platform/tenants -> HTTP 403"
                + " Forbidden")
    void getTenants_OwnerRole_Returns403() throws Exception {
        mockMvc.perform(
                        get("/api/v1/platform/tenants")
                                .header(InternalAuthFilter.USER_ID_HEADER, actor.toString())
                                .header(InternalAuthFilter.USER_ROLE_HEADER, "OWNER")
                                .header("Authorization", bearer("OWNER"))
                                .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, INTERNAL_SECRET)
                                .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @DisplayName(
            "Security 4: Chặn người dùng có role CASHIER gọi /api/v1/platform/tenants -> HTTP 403"
                + " Forbidden")
    void getTenants_CashierRole_Returns403() throws Exception {
        mockMvc.perform(
                        get("/api/v1/platform/tenants")
                                .header(InternalAuthFilter.USER_ID_HEADER, actor.toString())
                                .header(InternalAuthFilter.USER_ROLE_HEADER, "CASHIER")
                                .header("Authorization", bearer("CASHIER"))
                                .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, INTERNAL_SECRET)
                                .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @DisplayName(
            "Security 5: Cho phép người dùng SUPER_ADMIN gọi GET /api/v1/platform/tenants -> HTTP"
                + " 200 OK")
    void getTenants_SuperAdminRole_Returns200() throws Exception {
        TenantPlatformSummaryResponse summary =
                new TenantPlatformSummaryResponse(
                        UUID.randomUUID(),
                        "phuotquan",
                        "Tiệm Phượt Quán",
                        TenantStatus.ACTIVE,
                        SubscriptionPlan.GROWTH,
                        null,
                        null,
                        null,
                        Instant.now(),
                        UUID.randomUUID(),
                        "Nguyễn Văn Chủ",
                        "0901234567",
                        "chu@phuotquan.com");

        when(platformTenantService.getTenants(any(), any(), any(), any()))
                .thenReturn(new PageImpl<>(List.of(summary)));

        mockMvc.perform(
                        get("/api/v1/platform/tenants")
                                .header(InternalAuthFilter.USER_ID_HEADER, actor.toString())
                                .header(InternalAuthFilter.USER_ROLE_HEADER, "SUPER_ADMIN")
                                .header("Authorization", bearer("SUPER_ADMIN"))
                                .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, INTERNAL_SECRET)
                                .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.content[0].tenantCode").value("phuotquan"));
    }

    @Test
    @DisplayName(
            "Security 6: Chặn role OWNER gọi /api/v1/platform/audit-logs -> HTTP 403 Forbidden")
    void getAuditLogs_OwnerRole_Returns403() throws Exception {
        mockMvc.perform(
                        get("/api/v1/platform/audit-logs")
                                .header(InternalAuthFilter.USER_ID_HEADER, actor.toString())
                                .header(InternalAuthFilter.USER_ROLE_HEADER, "OWNER")
                                .header("Authorization", bearer("OWNER"))
                                .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, INTERNAL_SECRET)
                                .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(403));
        mockMvc.perform(
                        get(auditDetail)
                                .header(InternalAuthFilter.USER_ID_HEADER, actor.toString())
                                .header(InternalAuthFilter.USER_ROLE_HEADER, "OWNER")
                                .header("Authorization", bearer("OWNER"))
                                .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, INTERNAL_SECRET)
                                .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @DisplayName(
            "Security 7: Cho phép role SUPER_ADMIN gọi GET /api/v1/platform/audit-logs -> HTTP 200"
                + " OK")
    void getAuditLogs_SuperAdminRole_Returns200() throws Exception {
        PageResponse<PlatformAuditLogResponse> pageResponse =
                new PageResponse<>(List.of(), 0, 10, 0L, 0, true, true);

        when(platformAuditLogService.searchAuditLogs(any(), any(), any(), any(), any(), any()))
                .thenReturn(pageResponse);

        mockMvc.perform(
                        get("/api/v1/platform/audit-logs")
                                .header(InternalAuthFilter.USER_ID_HEADER, actor.toString())
                                .header(InternalAuthFilter.USER_ROLE_HEADER, "SUPER_ADMIN")
                                .header("Authorization", bearer("SUPER_ADMIN"))
                                .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, INTERNAL_SECRET)
                                .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
    }

    @Test
    void headerOnlyIdentityCannotAdmitPlatformRequests() throws Exception {
        mockMvc.perform(
                        get("/api/v1/platform/tenants")
                                .header(InternalAuthFilter.USER_ID_HEADER, actor.toString())
                                .header(InternalAuthFilter.USER_ROLE_HEADER, "SUPER_ADMIN")
                                .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, INTERNAL_SECRET))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    @DisplayName(
            "Security 8: Whitelist Path /api/v1/platform/auth/login cho phép đi qua không cần xác"
                + " thực")
    void platformAuthLogin_PermitAll_PassesWithoutAuth() throws Exception {
        // Gửi body rỗng -> Controller validation trả về 400 Bad Request, chứng minh đã qua được
        // Security Filter thành công
        mockMvc.perform(
                        post("/api/v1/platform/auth/login")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"))
                .andExpect(status().isBadRequest());
    }
}
