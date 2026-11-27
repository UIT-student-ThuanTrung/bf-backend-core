package com.bf.auth.security;

import com.bf.auth.dto.request.SupportAccessRequest;
import com.bf.auth.dto.response.SupportAccessResponse;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.TenantSupportAccessLog;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.SubscriptionPlan;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.TenantSupportAccessLogRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.service.PlatformSupportAccessService;
import com.bf.auth.service.AccessRevocationStore;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DisplayName("Security & Zero-Knowledge Test: Delegated Support Access (US-58 AC-5, AC-6)")
class SupportAccessSecurityTest {

    @Autowired
    private PlatformSupportAccessService supportAccessService;

    @Autowired
    private TenantRepository tenantRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TenantSupportAccessLogRepository accessLogRepository;

    @MockitoBean
    private AccessRevocationStore accessStore;

    private User admin;
    private Tenant tenant;

    @BeforeEach
    void setUp() {
        when(accessStore.now()).thenAnswer(c -> Instant.now());
        when(accessStore.issuance(any(),any())).thenAnswer(c -> new AccessRevocationStore.Snapshot(Instant.now(),0L,0L));
        when(accessStore.supportDeadline(any(),any(),any())).thenAnswer(c -> Instant.now().plusSeconds(7200));

        admin = User.builder()
                .username("superadmin_sec_test")
                .email("admin_sec@platform.com")
                .passwordHash("$2a$10$hashedAdminPassword123")
                .fullName("Platform Security Admin")
                .roleCode("SUPER_ADMIN")
                .status(UserStatus.ACTIVE)
                .twoFactorEnabled(true)
                .twoFactorSecret("JBSWY3DPEHPK3PXP")
                .build();
        admin = userRepository.save(admin);

        tenant = Tenant.builder()
                .tenantCode("sec-cafe")
                .tenantName("Security Cafe Test")
                .status(TenantStatus.ACTIVE)
                .subscriptionPlan(SubscriptionPlan.ENTERPRISE)
                .build();
        tenant = tenantRepository.save(tenant);
    }

    @Test
    @DisplayName("AC-5 & AC-6: Support Access Token sinh ra hợp lệ, ký RS256 và chứa claims ủy quyền")
    void supportAccess_GeneratesValidDelegatedToken() throws Exception {
        SupportAccessRequest request = new SupportAccessRequest(
                "TICKET-9999",
                "Khách hàng gọi báo lỗi hóa đơn thanh toán",
                60,
                "TERMS_OF_SERVICE_SECTION_8_2",
                true
        );

        SupportAccessResponse response = supportAccessService.grantSupportAccess(
                tenant.getId(), request, admin.getId(), "127.0.0.1", "SupportEngine/1.0");

        assertThat(response.accessToken()).isNotBlank();
        assertThat(response.expiresAt()).isAfter(Instant.now());

        // Giải mã JWT để thẩm tra claims
        SignedJWT signedJWT = SignedJWT.parse(response.accessToken());
        JWTClaimsSet claims = signedJWT.getJWTClaimsSet();

        assertThat(claims.getSubject()).isEqualTo(admin.getId().toString());
        assertThat(claims.getStringClaim("tenant_id")).isEqualTo(tenant.getId().toString());
        assertThat(claims.getStringClaim("role")).isEqualTo("SUPER_ADMIN");
        assertThat(claims.getBooleanClaim("is_support_access")).isTrue();
        assertThat(claims.getStringClaim("support_ticket")).isEqualTo("TICKET-9999");
        assertThat(claims.getStringClaim("support_session_id")).isEqualTo(response.sessionId().toString());

        // AC-6: Zero-Knowledge Verification: Không bao giờ rò rỉ password, pin, totpSecret trong JWT claims
        assertThat(claims.getClaims()).doesNotContainKeys("password", "pin", "password_hash", "pin_hash", "totpSecret");
    }

    @Test
    @DisplayName("AC-5: Thu hồi quyền Support Access (Revoke) đánh dấu log và vô hiệu hóa")
    void revokeSupportAccess_MarksLogAsRevoked() {
        SupportAccessRequest request = new SupportAccessRequest(
                "TICKET-8888",
                "Hỗ trợ kiểm tra cấu hình máy in",
                120,
                "TERMS_OF_SERVICE_SECTION_8_2",
                true
        );

        SupportAccessResponse response = supportAccessService.grantSupportAccess(
                tenant.getId(), request, admin.getId(), "127.0.0.1", "SupportEngine/1.0");

        supportAccessService.revokeSupportAccess(
                response.sessionId(), admin.getId(), "127.0.0.1", "SupportEngine/1.0");

        TenantSupportAccessLog accessLog = accessLogRepository.findById(response.sessionId()).orElseThrow();
        assertThat(accessLog.getRevokedAt()).isNotNull();
    }

    @Test
    @DisplayName("AC-5: Từ chối cấp quyền khi ToS consentVerified không được chấp thuận")
    void supportAccess_RejectedWhenConsentNotVerified() {
        SupportAccessRequest noConsentRequest = new SupportAccessRequest(
                "TICKET-7777",
                "Kiểm tra lỗi hệ thống",
                60,
                "TERMS_OF_SERVICE_SECTION_8_2",
                false
        );

        assertThrows(Exception.class, () -> supportAccessService.grantSupportAccess(
                tenant.getId(), noConsentRequest, admin.getId(), "127.0.0.1", "SupportEngine/1.0"));
    }
}
