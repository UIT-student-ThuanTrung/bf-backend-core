package com.bf.auth.service;

import com.bf.auth.dto.request.SupportAccessRequest;
import com.bf.auth.dto.response.PageResponse;
import com.bf.auth.dto.response.SupportAccessResponse;
import com.bf.auth.dto.response.TenantSupportAccessLogResponse;
import com.bf.auth.entity.PlatformAuditLog;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.TenantSupportAccessLog;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.AuditAction;
import com.bf.auth.entity.enums.SubscriptionPlan;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.repository.PlatformAuditLogRepository;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.TenantSupportAccessLogRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.service.impl.PlatformSupportAccessServiceImpl;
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
import static org.mockito.Mockito.lenient;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Unit Test: PlatformSupportAccessService")
class PlatformSupportAccessServiceTest {

    @Mock
    private TenantRepository tenantRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private TenantSupportAccessLogRepository tenantSupportAccessLogRepository;

    @Mock
    private PlatformAuditLogRepository platformAuditLogRepository;

    @Mock
    private JwtTokenService jwtTokenService;

    @Mock
    private AccessRevocationStore accessStore;

    @InjectMocks
    private PlatformSupportAccessServiceImpl platformSupportAccessService;

    private UUID tenantId;
    private UUID adminId;
    private Tenant tenant;
    private User admin;

    @BeforeEach
    void setUp() {
        lenient().when(accessStore.now()).thenAnswer(c -> Instant.now());

        tenantId = UUID.randomUUID();
        adminId = UUID.randomUUID();

        tenant = Tenant.builder()
                .id(tenantId)
                .tenantCode("trasuatac")
                .tenantName("Trà Sữa Tắc Platform")
                .status(TenantStatus.ACTIVE)
                .subscriptionPlan(SubscriptionPlan.GROWTH)
                .build();

        admin = User.builder()
                .id(adminId)
                .username("superadmin")
                .fullName("Platform Administrator")
                .roleCode("SUPER_ADMIN")
                .build();
    }

    @Test
    @DisplayName("Cấp quyền truy cập hỗ trợ thành công khi ToS được xác nhận")
    void grantSupportAccess_Success() {
        SupportAccessRequest request = new SupportAccessRequest(
                "TICKET-9981",
                "Kiểm tra lỗi đồng bộ hóa đơn",
                45,
                "TERMS_OF_SERVICE_SECTION_8_2",
                true
        );

        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
        when(userRepository.findById(adminId)).thenReturn(Optional.of(admin));
        when(jwtTokenService.generateSupportAccessToken(eq(admin), eq(tenant), eq("TICKET-9981"), any(UUID.class), eq(2700L)))
                .thenReturn("mock-delegated-support-jwt");

        when(tenantSupportAccessLogRepository.saveAndFlush(any(TenantSupportAccessLog.class))).thenAnswer(call -> {
            TenantSupportAccessLog saved=call.getArgument(0);saved.setId(UUID.randomUUID());return saved;
        });
        SupportAccessResponse response = platformSupportAccessService.grantSupportAccess(
                tenantId, request, adminId, "127.0.0.1", "AdminPortal/2.0"
        );

        assertThat(response).isNotNull();
        assertThat(response.tenantId()).isEqualTo(tenantId);
        assertThat(response.tenantCode()).isEqualTo("trasuatac");
        assertThat(response.ticketNumber()).isEqualTo("TICKET-9981");
        assertThat(response.accessToken()).isEqualTo("mock-delegated-support-jwt");
        assertThat(response.expiresInSeconds()).isEqualTo(2700L);
        assertThat(response.consentBasis()).isEqualTo("TERMS_OF_SERVICE_SECTION_8_2");

        ArgumentCaptor<TenantSupportAccessLog> logCaptor = ArgumentCaptor.forClass(TenantSupportAccessLog.class);
        verify(tenantSupportAccessLogRepository).saveAndFlush(logCaptor.capture());
        TenantSupportAccessLog savedLog = logCaptor.getValue();
        assertThat(savedLog.getTenantId()).isEqualTo(tenantId);
        assertThat(savedLog.getAdminId()).isEqualTo(adminId);
        assertThat(savedLog.getTicketNumber()).isEqualTo("TICKET-9981");

        ArgumentCaptor<PlatformAuditLog> auditCaptor = ArgumentCaptor.forClass(PlatformAuditLog.class);
        verify(platformAuditLogRepository).save(auditCaptor.capture());
        PlatformAuditLog savedAudit = auditCaptor.getValue();
        assertThat(savedAudit.getAction()).isEqualTo(AuditAction.SUPPORT_ACCESS_GRANTED);
        assertThat(savedAudit.getTargetTenantId()).isEqualTo(tenantId);
    }

    @Test
    @DisplayName("Cấp quyền hỗ trợ báo lỗi khi consentVerified = false")
    void grantSupportAccess_ConsentNotVerified_ThrowsException() {
        SupportAccessRequest request = new SupportAccessRequest(
                "TICKET-9981",
                "Kiểm tra đơn hàng",
                30,
                "TERMS_OF_SERVICE",
                false
        );

        assertThatThrownBy(() -> platformSupportAccessService.grantSupportAccess(
                tenantId, request, adminId, "127.0.0.1", "AdminPortal/2.0"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Terms of Service consent verification");
    }

    @Test
    @DisplayName("Cấp quyền hỗ trợ báo lỗi khi duration không hợp lệ (< 15 hoặc > 120 phút)")
    void grantSupportAccess_InvalidDuration_ThrowsException() {
        SupportAccessRequest requestShort = new SupportAccessRequest(
                "TICKET-9981", "Kiểm tra", 5, "TERMS_OF_SERVICE", true
        );
        assertThatThrownBy(() -> platformSupportAccessService.grantSupportAccess(
                tenantId, requestShort, adminId, "127.0.0.1", "AdminPortal/2.0"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("between 15 and 120 minutes");

        SupportAccessRequest requestLong = new SupportAccessRequest(
                "TICKET-9981", "Kiểm tra", 150, "TERMS_OF_SERVICE", true
        );
        assertThatThrownBy(() -> platformSupportAccessService.grantSupportAccess(
                tenantId, requestLong, adminId, "127.0.0.1", "AdminPortal/2.0"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("between 15 and 120 minutes");
    }

    @Test
    @DisplayName("Cấp quyền hỗ trợ báo lỗi khi tenant không tồn tại")
    void grantSupportAccess_TenantNotFound_ThrowsException() {
        SupportAccessRequest request = new SupportAccessRequest(
                "TICKET-9981", "Kiểm tra", 30, "TERMS_OF_SERVICE", true
        );
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> platformSupportAccessService.grantSupportAccess(
                tenantId, request, adminId, "127.0.0.1", "AdminPortal/2.0"))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Tenant not found");
    }

    @Test
    @DisplayName("Thu hồi sớm phiên hỗ trợ kỹ thuật và ghi nhận audit log")
    void revokeSupportAccess_Success() {
        UUID sessionId = UUID.randomUUID();
        TenantSupportAccessLog accessLog = TenantSupportAccessLog.builder()
                .id(sessionId)
                .tenantId(tenantId)
                .adminId(adminId)
                .ticketNumber("TICKET-9981")
                .reason("Kiểm tra")
                .expiresAt(Instant.now().plusSeconds(1800))
                .build();

        when(tenantSupportAccessLogRepository.findLockedById(sessionId)).thenReturn(Optional.of(accessLog));
        when(userRepository.findById(adminId)).thenReturn(Optional.of(admin));

        platformSupportAccessService.revokeSupportAccess(sessionId, adminId, "127.0.0.1", "AdminPortal/2.0");

        assertThat(accessLog.getRevokedAt()).isNotNull();
        verify(tenantSupportAccessLogRepository).save(accessLog);

        ArgumentCaptor<PlatformAuditLog> auditCaptor = ArgumentCaptor.forClass(PlatformAuditLog.class);
        verify(platformAuditLogRepository).save(auditCaptor.capture());
        PlatformAuditLog savedAudit = auditCaptor.getValue();
        assertThat(savedAudit.getAction()).isEqualTo(AuditAction.SUPPORT_ACCESS_REVOKED);
        assertThat(savedAudit.getTargetTenantId()).isEqualTo(tenantId);
    }

    @Test
    @DisplayName("Tra cứu danh sách các phiên hỗ trợ kỹ thuật của một gian hàng")
    void getSupportSessions_Success() {
        when(tenantRepository.existsById(tenantId)).thenReturn(true);

        UUID sessionId = UUID.randomUUID();
        TenantSupportAccessLog accessLog = TenantSupportAccessLog.builder()
                .id(sessionId)
                .tenantId(tenantId)
                .adminId(adminId)
                .ticketNumber("TICKET-9981")
                .reason("Kiểm tra lỗi dữ liệu")
                .consentBasis("TERMS_OF_SERVICE")
                .expiresAt(Instant.now().plusSeconds(1800))
                .createdAt(Instant.now())
                .build();

        Page<TenantSupportAccessLog> logPage = new PageImpl<>(List.of(accessLog), PageRequest.of(0, 10), 1);
        when(tenantSupportAccessLogRepository.findByTenantIdOrderByCreatedAtDesc(eq(tenantId), any(Pageable.class)))
                .thenReturn(logPage);
        when(userRepository.findById(adminId)).thenReturn(Optional.of(admin));

        PageResponse<TenantSupportAccessLogResponse> result = platformSupportAccessService.getSupportSessions(
                tenantId, PageRequest.of(0, 10)
        );

        assertThat(result).isNotNull();
        assertThat(result.content()).hasSize(1);
        assertThat(result.content().get(0).ticketNumber()).isEqualTo("TICKET-9981");
        assertThat(result.content().get(0).adminUsername()).isEqualTo("superadmin");
        assertThat(result.content().get(0).isActive()).isTrue();
    }
}
