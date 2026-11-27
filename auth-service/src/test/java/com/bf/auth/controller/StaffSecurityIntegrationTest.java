package com.bf.auth.controller;

import com.bf.common.security.InternalAuthFilter;
import com.bf.auth.dto.request.CreateStaffRequest;
import com.bf.auth.dto.response.StaffResponse;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.StaffRole;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.service.JwtTokenService;
import com.bf.auth.service.AccessRevocationStore;
import com.bf.auth.service.AccessVerificationService;
import com.bf.auth.exception.RevocationOperationException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import com.bf.auth.service.StaffService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@DisplayName("Security Integration Test: Xác thực và phân quyền cho Staff Management API")
class StaffSecurityIntegrationTest {

    private MockMvc mockMvc;
    private final Set<String> issued = ConcurrentHashMap.newKeySet();
    @MockitoBean private AccessRevocationStore accessStore;
    @MockitoBean private AccessVerificationService authority;

    private String issue(User user, UUID tenant) {
        // Only explicitly registered actors receive an issuance snapshot. Real JWT signing
        // and the normal RSA/filter/RBAC chain remain active.
        when(accessStore.issuance(user.getId(),tenant)).thenReturn(new AccessRevocationStore.Snapshot(Instant.now(),0L,0L));
        String token=jwtTokenService.generateStaffToken(user,tenant,null);issued.add(token);return token;
    }
    private String bearer(UUID user,UUID tenant,String role) {
        return "Bearer "+issue(User.builder().id(user).tenantId(tenant).roleCode(role).username("qa-fixture")
                .fullName("QA").status(UserStatus.ACTIVE).build(),tenant);
    }

    @Autowired
    private WebApplicationContext context;

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Autowired
    private JwtTokenService jwtTokenService;

    @MockitoBean
    private StaffService staffService;

    @BeforeEach
    void setUp() {
        when(authority.verify(anyString(),anyString(),anyString(),anyString())).thenAnswer(call -> {
            String token=call.getArgument(0),method=call.getArgument(1),path=call.getArgument(2),profile=call.getArgument(3);
            if(!issued.contains(token) || !"POST".equals(method) || !"/api/v1/auth/staffs".equals(path) || !"AUTH".equals(profile))
                throw new RevocationOperationException(401);
            return new AccessVerificationService.Decision(AccessVerificationService.digest(token),
                    AccessVerificationService.digest(method+"\n"+path+"\n"+profile),1000);
        });
        mockMvc = MockMvcBuilders.webAppContextSetup(context)
                .apply(springSecurity())
                .build();
    }

    @Test
    @DisplayName("Chặn request chưa xác thực khi gọi POST /api/v1/auth/staffs -> HTTP 401 Unauthorized")
    void createStaff_Unauthenticated_Returns401() throws Exception {
        CreateStaffRequest request = new CreateStaffRequest(
                "thungan1",
                "1234",
                "Nguyễn Văn A",
                StaffRole.CASHIER
        );

        mockMvc.perform(post("/api/v1/auth/staffs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    @DisplayName("Chặn request giả mạo header nội bộ khi thiếu hoặc sai X-Internal-Secret -> HTTP 401 Unauthorized")
    void createStaff_SpoofedHeaders_WithoutSecret_Returns401() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        CreateStaffRequest request = new CreateStaffRequest(
                "hacker_staff",
                "1234",
                "Hacker Tấn Công",
                StaffRole.CASHIER
        );

        mockMvc.perform(post("/api/v1/auth/staffs")
                        .header("X-Tenant-Id", tenantId.toString())
                        .header(InternalAuthFilter.USER_ID_HEADER, userId.toString())
                        .header(InternalAuthFilter.USER_ROLE_HEADER, "OWNER")
                        .header(HttpHeaders.AUTHORIZATION, bearer(userId,tenantId,"OWNER"))
                        // Cố tình gửi sai X-Internal-Secret
                        .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, "invalid-secret-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value(containsString("internal gateway secret")));
    }

    @Test
    @DisplayName("Chặn request role CASHIER (không có quyền OWNER) qua Header nội bộ -> HTTP 403 Forbidden")
    void createStaff_ForbiddenRole_ViaInternalHeaders_Returns403() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        CreateStaffRequest request = new CreateStaffRequest(
                "thungan1",
                "1234",
                "Nguyễn Văn A",
                StaffRole.CASHIER
        );

        mockMvc.perform(post("/api/v1/auth/staffs")
                        .header("X-Tenant-Id", tenantId.toString())
                        .header(InternalAuthFilter.USER_ID_HEADER, userId.toString())
                        .header(InternalAuthFilter.USER_ROLE_HEADER, "CASHIER")
                        .header(HttpHeaders.AUTHORIZATION, bearer(userId,tenantId,"CASHIER"))
                        .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, "bf-internal-secret-token-2026")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @DisplayName("Cho phép request role OWNER qua Header nội bộ từ Gateway có Secret -> HTTP 201 Created")
    void createStaff_OwnerRole_ViaInternalHeaders_Returns201() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        CreateStaffRequest request = new CreateStaffRequest(
                "thungan1",
                "1234",
                "Nguyễn Văn A",
                StaffRole.CASHIER
        );

        StaffResponse response = new StaffResponse(
                UUID.randomUUID(),
                tenantId,
                "thungan1",
                "Nguyễn Văn A",
                "CASHIER",
                UserStatus.ACTIVE,
                Instant.now()
        );

        when(staffService.createStaff(any(CreateStaffRequest.class))).thenReturn(response);

        mockMvc.perform(post("/api/v1/auth/staffs")
                        .header("X-Tenant-Id", tenantId.toString())
                        .header(InternalAuthFilter.USER_ID_HEADER, userId.toString())
                        .header(InternalAuthFilter.USER_ROLE_HEADER, "OWNER")
                        .header(HttpHeaders.AUTHORIZATION, bearer(userId,tenantId,"OWNER"))
                        .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, "bf-internal-secret-token-2026")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.username").value("thungan1"))
                .andExpect(jsonPath("$.data.roleCode").value("CASHIER"));
    }

    @Test
    @DisplayName("Chặn request role CASHIER khi gửi Bearer JWT token trực tiếp -> HTTP 403 Forbidden")
    void createStaff_ForbiddenRole_ViaBearerJwt_Returns403() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        User cashierUser = User.builder()
                .id(userId)
                .tenantId(tenantId)
                .username("cashier1")
                .roleCode("CASHIER")
                .fullName("Thu Ngân 1")
                .status(UserStatus.ACTIVE)
                .build();

        String cashierToken = issue(cashierUser, tenantId);

        CreateStaffRequest request = new CreateStaffRequest(
                "thungan2",
                "1234",
                "Nguyễn Văn B",
                StaffRole.CASHIER
        );

        mockMvc.perform(post("/api/v1/auth/staffs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + cashierToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @DisplayName("Cho phép request role OWNER khi gửi Bearer JWT token trực tiếp -> HTTP 201 Created")
    void createStaff_OwnerRole_ViaBearerJwt_Returns201() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();

        User ownerUser = User.builder()
                .id(ownerId)
                .tenantId(tenantId)
                .username("store_owner")
                .roleCode("OWNER")
                .fullName("Chủ Quán 1")
                .status(UserStatus.ACTIVE)
                .build();

        String ownerToken = issue(ownerUser, tenantId);

        CreateStaffRequest request = new CreateStaffRequest(
                "thungan2",
                "1234",
                "Nguyễn Văn B",
                StaffRole.CASHIER
        );

        StaffResponse response = new StaffResponse(
                UUID.randomUUID(),
                tenantId,
                "thungan2",
                "Nguyễn Văn B",
                "CASHIER",
                UserStatus.ACTIVE,
                Instant.now()
        );

        when(staffService.createStaff(any(CreateStaffRequest.class))).thenReturn(response);

        mockMvc.perform(post("/api/v1/auth/staffs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.username").value("thungan2"))
                .andExpect(jsonPath("$.data.roleCode").value("CASHIER"));
    }
    @Test
    void headerOnlyStaffManagementIsDenied() throws Exception {
        mockMvc.perform(post("/api/v1/auth/staffs")
                        .header("X-Tenant-Id",UUID.randomUUID().toString())
                        .header(InternalAuthFilter.USER_ID_HEADER,UUID.randomUUID().toString())
                        .header(InternalAuthFilter.USER_ROLE_HEADER,"OWNER")
                        .header(InternalAuthFilter.INTERNAL_SECRET_HEADER,"bf-internal-secret-token-2026")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(401));
    }

}
