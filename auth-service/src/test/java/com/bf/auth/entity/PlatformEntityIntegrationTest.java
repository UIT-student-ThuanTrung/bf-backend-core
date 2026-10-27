package com.bf.auth.entity;

import com.bf.auth.entity.enums.AuditAction;
import com.bf.auth.entity.enums.SubscriptionPlan;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.repository.PlatformAuditLogRepository;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.TenantSupportAccessLogRepository;
import com.bf.auth.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DisplayName("Integration Test: Platform Admin Entity Modeling & Repositories (Task 1)")
class PlatformEntityIntegrationTest {

    @Autowired
    private TenantRepository tenantRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlatformAuditLogRepository platformAuditLogRepository;

    @Autowired
    private TenantSupportAccessLogRepository tenantSupportAccessLogRepository;

    @Test
    @DisplayName("Tenant Entity lưu đúng thông tin Subscription Plan và Suspension Details")
    void testTenantEntity_SubscriptionAndSuspension() {
        Tenant tenant = Tenant.builder()
                .tenantCode("platformteststore")
                .tenantName("Platform Test Store")
                .status(TenantStatus.ACTIVE)
                .subscriptionPlan(SubscriptionPlan.GROWTH)
                .planExpiresAt(Instant.now().plus(30, ChronoUnit.DAYS))
                .build();

        Tenant saved = tenantRepository.save(tenant);
        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getSubscriptionPlan()).isEqualTo(SubscriptionPlan.GROWTH);
        assertThat(saved.getPlanExpiresAt()).isNotNull();

        // Cập nhật trạng thái SUSPENDED
        saved.setStatus(TenantStatus.SUSPENDED);
        saved.setSuspensionReason("Chậm thanh toán phí dịch vụ");
        saved.setSuspendedAt(Instant.now());
        Tenant updated = tenantRepository.save(saved);

        assertThat(updated.getStatus()).isEqualTo(TenantStatus.SUSPENDED);
        assertThat(updated.getSuspensionReason()).isEqualTo("Chậm thanh toán phí dịch vụ");
        assertThat(updated.getSuspendedAt()).isNotNull();
    }

    @Test
    @DisplayName("User Entity lưu đúng vai trò SUPER_ADMIN và thông tin 2FA")
    void testUserEntity_SuperAdminAndTwoFactor() {
        User superAdmin = User.builder()
                .username("superadmin@platform.com")
                .email("superadmin@platform.com")
                .fullName("Platform Administrator")
                .roleCode("SUPER_ADMIN")
                .status(UserStatus.ACTIVE)
                .twoFactorEnabled(true)
                .twoFactorSecret("JBSWY3DPEHPK3PXP")
                .build();

        User saved = userRepository.save(superAdmin);
        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getRoleCode()).isEqualTo("SUPER_ADMIN");
        assertThat(saved.isTwoFactorEnabled()).isTrue();
        assertThat(saved.getTwoFactorSecret()).isEqualTo("JBSWY3DPEHPK3PXP");
    }

    @Test
    @DisplayName("PlatformAuditLog Entity lưu và truy vấn thành công với details JSON")
    void testPlatformAuditLog_PersistenceAndQuery() {
        User admin = userRepository.save(User.builder()
                .username("auditor@platform.com")
                .email("auditor@platform.com")
                .fullName("Platform Auditor")
                .roleCode("SUPER_ADMIN")
                .status(UserStatus.ACTIVE)
                .build());

        Tenant tenant = tenantRepository.save(Tenant.builder()
                .tenantCode("auditstore")
                .tenantName("Audit Store")
                .status(TenantStatus.ACTIVE)
                .build());

        Map<String, Object> details = Map.of(
                "previousPlan", "FREE_TRIAL",
                "newPlan", "ENTERPRISE",
                "priceVnd", 1500000
        );

        PlatformAuditLog log = PlatformAuditLog.builder()
                .adminId(admin.getId())
                .adminUsername(admin.getUsername())
                .action(AuditAction.CHANGE_SUBSCRIPTION_PLAN)
                .targetTenantId(tenant.getId())
                .details(details)
                .reason("Nâng cấp gói dịch vụ định kỳ theo hợp đồng HĐ-2026-09")
                .ipAddress("192.168.1.100")
                .userAgent("Mozilla/5.0 Chrome/120.0")
                .build();

        PlatformAuditLog saved = platformAuditLogRepository.save(log);
        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getCreatedAt()).isNotNull();
        assertThat(saved.getDetails()).containsEntry("newPlan", "ENTERPRISE");

        var page = platformAuditLogRepository.findByTargetTenantIdOrderByCreatedAtDesc(
                tenant.getId(), PageRequest.of(0, 10));
        assertThat(page.getTotalElements()).isGreaterThanOrEqualTo(1);
        assertThat(page.getContent().get(0).getAction()).isEqualTo(AuditAction.CHANGE_SUBSCRIPTION_PLAN);
    }

    @Test
    @DisplayName("TenantSupportAccessLog Entity lưu phiên hỗ trợ và kiểm tra trạng thái isActive")
    void testTenantSupportAccessLog_PersistenceAndActiveCheck() {
        User admin = userRepository.save(User.builder()
                .username("supporteng@platform.com")
                .email("supporteng@platform.com")
                .fullName("Support Engineer")
                .roleCode("SUPER_ADMIN")
                .status(UserStatus.ACTIVE)
                .build());

        Tenant tenant = tenantRepository.save(Tenant.builder()
                .tenantCode("supportstore")
                .tenantName("Support Store")
                .status(TenantStatus.ACTIVE)
                .build());

        TenantSupportAccessLog accessLog = TenantSupportAccessLog.builder()
                .tenantId(tenant.getId())
                .adminId(admin.getId())
                .ticketNumber("TICKET-BF-8899")
                .reason("Điều tra sự cố đồng bộ đơn hàng từ KDS sang Bếp")
                .consentBasis("TERMS_OF_SERVICE")
                .expiresAt(Instant.now().plus(45, ChronoUnit.MINUTES))
                .build();

        TenantSupportAccessLog saved = tenantSupportAccessLogRepository.save(accessLog);
        assertThat(saved.getId()).isNotNull();
        assertThat(saved.isActive()).isTrue();
        assertThat(saved.getCreatedAt()).isNotNull();

        var activeLogs = tenantSupportAccessLogRepository.findByTenantIdAndRevokedAtIsNullAndExpiresAtAfter(
                tenant.getId(), Instant.now());
        assertThat(activeLogs).isNotEmpty();
        assertThat(activeLogs.get(0).getTicketNumber()).isEqualTo("TICKET-BF-8899");

        // Thu hồi phiên sớm
        saved.setRevokedAt(Instant.now());
        tenantSupportAccessLogRepository.save(saved);
        assertThat(saved.isActive()).isFalse();
    }
}

