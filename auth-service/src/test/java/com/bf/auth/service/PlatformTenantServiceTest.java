package com.bf.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bf.auth.dto.projection.PlanCountProjection;
import com.bf.auth.dto.request.ChangePlanRequest;
import com.bf.auth.dto.request.UpdateTenantStatusRequest;
import com.bf.auth.dto.response.TenantDetailPlatformResponse;
import com.bf.auth.dto.response.TenantMetricsResponse;
import com.bf.auth.dto.response.TenantPlatformSummaryResponse;
import com.bf.auth.entity.PlatformAuditLog;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.AuditAction;
import com.bf.auth.entity.enums.SubscriptionPlan;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.repository.PlatformAuditLogRepository;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.TenantSupportAccessLogRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.service.impl.PlatformTenantServiceImpl;
import com.bf.common.exception.ResourceNotFoundException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ExtendWith(MockitoExtension.class)
@DisplayName("Unit Test: PlatformTenantService")
class PlatformTenantServiceTest {

    @Mock private TenantRepository tenantRepository;

    @Mock private UserRepository userRepository;

    @Mock private PlatformAuditLogRepository platformAuditLogRepository;

    @Mock private TenantSupportAccessLogRepository tenantSupportAccessLogRepository;

    @Mock private TokenRevocationService tokenRevocationService;

    @Mock private AccessRevocationStore accessStore;

    @Mock private TenantLockConfirmationService lockConfirmations;

    @InjectMocks private PlatformTenantServiceImpl platformTenantService;

    private UUID tenantId;
    private UUID ownerId;
    private UUID adminId;
    private Tenant tenant;
    private User owner;
    private User admin;

    @BeforeEach
    void setUp() {
        tenantId = UUID.randomUUID();
        ownerId = UUID.randomUUID();
        adminId = UUID.randomUUID();

        tenant =
                Tenant.builder()
                        .id(tenantId)
                        .tenantCode("trasuatac")
                        .tenantName("Trà Sữa Tắc Platform")
                        .ownerId(ownerId)
                        .status(TenantStatus.ACTIVE)
                        .subscriptionPlan(SubscriptionPlan.STARTER)
                        .planExpiresAt(Instant.now().plusSeconds(86400 * 30))
                        .createdAt(Instant.now().minusSeconds(86400 * 10))
                        .build();

        owner =
                User.builder()
                        .id(ownerId)
                        .username("owner123")
                        .fullName("Chủ Quán Nguyễn Văn A")
                        .phone("0987654321")
                        .email("owner@gmail.com")
                        .roleCode("OWNER")
                        .build();

        admin =
                User.builder()
                        .id(adminId)
                        .username("superadmin")
                        .fullName("Platform Administrator")
                        .roleCode("SUPER_ADMIN")
                        .build();
    }

    @Test
    @DisplayName("Tìm kiếm danh sách gian hàng thành công")
    void getTenants_Success() {
        Pageable pageable = PageRequest.of(0, 10);
        TenantPlatformSummaryResponse summary =
                new TenantPlatformSummaryResponse(
                        tenantId,
                        "trasuatac",
                        "Trà Sữa Tắc Platform",
                        TenantStatus.ACTIVE,
                        SubscriptionPlan.STARTER,
                        tenant.getPlanExpiresAt(),
                        null,
                        null,
                        tenant.getCreatedAt(),
                        ownerId,
                        owner.getFullName(),
                        owner.getPhone(),
                        owner.getEmail());
        Page<TenantPlatformSummaryResponse> page = new PageImpl<>(List.of(summary));

        when(tenantRepository.searchTenants(
                        eq("trasua"),
                        eq(TenantStatus.ACTIVE),
                        eq(SubscriptionPlan.STARTER),
                        any(Pageable.class)))
                .thenReturn(page);

        Page<TenantPlatformSummaryResponse> result =
                platformTenantService.getTenants(
                        "trasua", TenantStatus.ACTIVE, SubscriptionPlan.STARTER, pageable);

        assertThat(result).isNotNull();
        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).tenantCode()).isEqualTo("trasuatac");
    }

    @Test
    @DisplayName("Xem chi tiết gian hàng thành công bao gồm thông tin chủ quán")
    void getTenantDetail_Success() {
        when(accessStore.now()).thenReturn(Instant.now());
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner));
        when(tenantSupportAccessLogRepository
                        .findFirstByTenantIdAndRevokedAtIsNullAndExpiresAtAfterOrderByCreatedAtDesc(
                                eq(tenantId), any(Instant.class)))
                .thenReturn(Optional.empty());

        TenantDetailPlatformResponse detail = platformTenantService.getTenantDetail(tenantId);

        assertThat(detail).isNotNull();
        assertThat(detail.id()).isEqualTo(tenantId);
        assertThat(detail.tenantCode()).isEqualTo("trasuatac");
        assertThat(detail.ownerFullName()).isEqualTo("Chủ Quán Nguyễn Văn A");
        assertThat(detail.hasActiveSupportSession()).isFalse();
    }

    @Test
    @DisplayName("Xem chi tiết gian hàng ném ngoại lệ khi tenant không tồn tại")
    void getTenantDetail_NotFound_ThrowsException() {
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> platformTenantService.getTenantDetail(tenantId))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Tenant not found");
    }

    @Test
    @DisplayName("Khóa gian hàng (SUSPENDED): cập nhật status, ghi Redis revocation và audit log")
    void updateTenantStatus_LockTenant_Success() {
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
        when(userRepository.findById(adminId)).thenReturn(Optional.of(admin));
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner));

        UpdateTenantStatusRequest request =
                new UpdateTenantStatusRequest(
                        TenantStatus.SUSPENDED, "Chưa thanh toán phí dịch vụ");

        TenantPlatformSummaryResponse response =
                platformTenantService.updateTenantStatus(
                        tenantId, request, adminId, "192.168.1.1", "Chrome/120.0");

        assertThat(response.status()).isEqualTo(TenantStatus.SUSPENDED);
        assertThat(tenant.getStatus()).isEqualTo(TenantStatus.SUSPENDED);
        assertThat(tenant.getSuspensionReason()).isEqualTo("Chưa thanh toán phí dịch vụ");
        assertThat(tenant.getSuspendedAt()).isNotNull();

        verify(tokenRevocationService).revokeTenant(tenantId);
        verify(tenantRepository).save(tenant);

        ArgumentCaptor<PlatformAuditLog> logCaptor =
                ArgumentCaptor.forClass(PlatformAuditLog.class);
        verify(platformAuditLogRepository).save(logCaptor.capture());
        PlatformAuditLog savedLog = logCaptor.getValue();
        assertThat(savedLog.getAction()).isEqualTo(AuditAction.TENANT_LOCK);
        assertThat(savedLog.getTargetTenantId()).isEqualTo(tenantId);
        assertThat(savedLog.getAdminId()).isEqualTo(adminId);
    }

    @Test
    @DisplayName("Mở khóa gian hàng (ACTIVE): cập nhật status, gỡ bỏ Redis revocation và audit log")
    void updateTenantStatus_UnlockTenant_Success() {
        tenant.setStatus(TenantStatus.SUSPENDED);
        tenant.setSuspensionReason("Tạm khóa trước đó");
        tenant.setSuspendedAt(Instant.now().minusSeconds(3600));

        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
        when(userRepository.findById(adminId)).thenReturn(Optional.of(admin));
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner));

        UpdateTenantStatusRequest request =
                new UpdateTenantStatusRequest(TenantStatus.ACTIVE, "Đã đóng phí dịch vụ đầy đủ");

        TenantPlatformSummaryResponse response =
                platformTenantService.updateTenantStatus(
                        tenantId, request, adminId, "192.168.1.1", "Chrome/120.0");

        assertThat(response.status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(tenant.getStatus()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(tenant.getSuspensionReason()).isNull();
        assertThat(tenant.getSuspendedAt()).isNull();

        verify(tokenRevocationService).unrevokeTenant(tenantId);
        verify(tenantRepository).save(tenant);

        ArgumentCaptor<PlatformAuditLog> logCaptor =
                ArgumentCaptor.forClass(PlatformAuditLog.class);
        verify(platformAuditLogRepository).save(logCaptor.capture());
        PlatformAuditLog savedLog = logCaptor.getValue();
        assertThat(savedLog.getAction()).isEqualTo(AuditAction.TENANT_UNLOCK);
    }

    @Test
    @DisplayName("Thay đổi gói cước (Subscription Plan): cập nhật plan, hạn dùng và ghi audit log")
    void updateSubscriptionPlan_Success() {
        when(tenantRepository.findLockedById(tenantId)).thenReturn(Optional.of(tenant));
        when(userRepository.findById(adminId)).thenReturn(Optional.of(admin));
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner));

        Instant newExpiry = Instant.now().plusSeconds(86400 * 365);
        ChangePlanRequest request =
                new ChangePlanRequest(
                        SubscriptionPlan.ENTERPRISE,
                        newExpiry,
                        "Hợp đồng khách hàng doanh nghiệp 1 năm");

        TenantPlatformSummaryResponse response =
                platformTenantService.updateSubscriptionPlan(
                        tenantId, request, adminId, "127.0.0.1", "AdminPortal/2.0");

        assertThat(response.subscriptionPlan()).isEqualTo(SubscriptionPlan.ENTERPRISE);
        assertThat(tenant.getSubscriptionPlan()).isEqualTo(SubscriptionPlan.ENTERPRISE);
        assertThat(tenant.getPlanExpiresAt()).isEqualTo(newExpiry);

        verify(tenantRepository).save(tenant);

        ArgumentCaptor<PlatformAuditLog> logCaptor =
                ArgumentCaptor.forClass(PlatformAuditLog.class);
        verify(platformAuditLogRepository).save(logCaptor.capture());
        PlatformAuditLog savedLog = logCaptor.getValue();
        assertThat(savedLog.getAction()).isEqualTo(AuditAction.CHANGE_SUBSCRIPTION_PLAN);
        assertThat(savedLog.getDetails().get("previousPlan"))
                .isEqualTo(SubscriptionPlan.STARTER.name());
        assertThat(savedLog.getDetails().get("newPlan"))
                .isEqualTo(SubscriptionPlan.ENTERPRISE.name());
    }

    @Test
    @DisplayName("Lấy thống kê chỉ số gian hàng thành công")
    void getTenantMetrics_Success() {
        when(tenantRepository.count()).thenReturn(100L);
        when(tenantRepository.countByStatus(TenantStatus.ACTIVE)).thenReturn(85L);
        when(tenantRepository.countByStatus(TenantStatus.SUSPENDED)).thenReturn(10L);
        when(tenantRepository.countByStatus(TenantStatus.INACTIVE)).thenReturn(5L);

        PlanCountProjection p1 = mock(PlanCountProjection.class);
        when(p1.getPlan()).thenReturn(SubscriptionPlan.STARTER);
        when(p1.getCount()).thenReturn(50L);

        PlanCountProjection p2 = mock(PlanCountProjection.class);
        when(p2.getPlan()).thenReturn(SubscriptionPlan.GROWTH);
        when(p2.getCount()).thenReturn(35L);

        when(tenantRepository.countGroupedBySubscriptionPlan()).thenReturn(List.of(p1, p2));

        TenantMetricsResponse metrics = platformTenantService.getTenantMetrics();

        assertThat(metrics.totalTenants()).isEqualTo(100L);
        assertThat(metrics.activeTenants()).isEqualTo(85L);
        assertThat(metrics.suspendedTenants()).isEqualTo(10L);
        assertThat(metrics.inactiveTenants()).isEqualTo(5L);
        assertThat(metrics.planDistribution().get("STARTER")).isEqualTo(50L);
        assertThat(metrics.planDistribution().get("GROWTH")).isEqualTo(35L);
        assertThat(metrics.planDistribution().get("ENTERPRISE")).isEqualTo(0L);
    }
}
