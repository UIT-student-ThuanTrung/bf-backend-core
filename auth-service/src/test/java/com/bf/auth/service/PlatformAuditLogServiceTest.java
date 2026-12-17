package com.bf.auth.service;

import com.bf.auth.dto.response.PageResponse;
import com.bf.auth.dto.response.PlatformAuditLogResponse;
import com.bf.auth.entity.PlatformAuditLog;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.enums.AuditAction;
import com.bf.auth.repository.PlatformAuditLogRepository;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.service.impl.PlatformAuditLogServiceImpl;
import com.bf.common.exception.BadRequestException;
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
import org.springframework.data.jpa.domain.Specification;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Unit Test: PlatformAuditLogService")
class PlatformAuditLogServiceTest {

    @Mock
    private PlatformAuditLogRepository platformAuditLogRepository;

    @Mock
    private TenantRepository tenantRepository;

    @org.mockito.Mock private AuthSqlScope sqlScope;
    @InjectMocks
    private PlatformAuditLogServiceImpl platformAuditLogService;

    private UUID adminId;
    private UUID tenantId;
    private UUID logId;
    private Tenant tenant;
    private PlatformAuditLog auditLog;

    @BeforeEach
    void setUp() {
        adminId = UUID.randomUUID();
        tenantId = UUID.randomUUID();
        logId = UUID.randomUUID();

        tenant = Tenant.builder()
                .id(tenantId)
                .tenantCode("trasuatac")
                .tenantName("Trà Sữa Tắc Platform")
                .build();

        auditLog = PlatformAuditLog.builder()
                .id(logId)
                .adminId(adminId)
                .adminUsername("superadmin")
                .action(AuditAction.TENANT_LOCK)
                .targetTenantId(tenantId)
                .reason("Vi phạm chính sách thanh toán")
                .details(Map.of("previousStatus", "ACTIVE", "newStatus", "SUSPENDED"))
                .ipAddress("127.0.0.1")
                .userAgent("AdminPortal/2.0")
                .createdAt(Instant.now())
                .build();
    }

    @Test
    @DisplayName("Ghi nhận nhật ký kiểm toán thành công và tự động làm sạch (sanitize) trường nhạy cảm")
    void logAction_SanitizesSensitiveFields_Success() {
        Map<String, Object> details = new HashMap<>();
        details.put("username", "admin01");
        details.put("password", "SecretPassword123!");
        details.put("pin", "1234");
        details.put("totpSecret", "JBSWY3DPEHPK3PXP");

        platformAuditLogService.logAction(
                adminId, "superadmin", AuditAction.SUPER_ADMIN_LOGIN, null,
                "Admin login step 1", details, "192.168.1.1", "Chrome/120.0"
        );

        ArgumentCaptor<PlatformAuditLog> captor = ArgumentCaptor.forClass(PlatformAuditLog.class);
        verify(platformAuditLogRepository).save(captor.capture());

        PlatformAuditLog saved = captor.getValue();
        assertThat(saved.getAdminId()).isEqualTo(adminId);
        assertThat(saved.getAdminUsername()).isEqualTo("superadmin");
        assertThat(saved.getAction()).isEqualTo(AuditAction.SUPER_ADMIN_LOGIN);
        assertThat(saved.getDetails().get("username")).isEqualTo("admin01");
        assertThat(saved.getDetails().get("password")).isEqualTo("******");
        assertThat(saved.getDetails().get("pin")).isEqualTo("******");
        assertThat(saved.getDetails().get("totpSecret")).isEqualTo("******");
    }

    @Test
    @DisplayName("Tìm kiếm và phân trang nhật ký kiểm toán thành công kèm nạp thông tin gian hàng mục tiêu")
    void searchAuditLogs_Success() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<PlatformAuditLog> page = new PageImpl<>(List.of(auditLog), pageable, 1);

        when(platformAuditLogRepository.findAll(any(Specification.class), eq(pageable))).thenReturn(page);
        when(tenantRepository.findAllById(eq(Set.of(tenantId)))).thenReturn(List.of(tenant));

        PageResponse<PlatformAuditLogResponse> response = platformAuditLogService.searchAuditLogs(
                AuditAction.TENANT_LOCK, tenantId, adminId, null, null, pageable
        );

        assertThat(response).isNotNull();
        assertThat(response.content()).hasSize(1);
        PlatformAuditLogResponse first = response.content().get(0);
        assertThat(first.id()).isEqualTo(logId);
        assertThat(first.action()).isEqualTo(AuditAction.TENANT_LOCK);
        assertThat(first.targetTenantId()).isEqualTo(tenantId);
        assertThat(first.targetTenantCode()).isEqualTo("trasuatac");
        assertThat(first.targetTenantName()).isEqualTo("Trà Sữa Tắc Platform");
    }

    @Test
    @DisplayName("Tìm kiếm báo lỗi BadRequestException khi fromDate lớn hơn toDate")
    void searchAuditLogs_FromDateAfterToDate_ThrowsBadRequest() {
        Instant fromDate = Instant.now().plusSeconds(3600);
        Instant toDate = Instant.now();
        Pageable pageable = PageRequest.of(0, 10);

        assertThatThrownBy(() -> platformAuditLogService.searchAuditLogs(null, null, null, fromDate, toDate, pageable))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("fromDate must be before or equal to toDate");
    }

    @Test
    @DisplayName("Xem chi tiết một bản ghi nhật ký kiểm toán thành công")
    void getAuditLogDetail_Success() {
        when(platformAuditLogRepository.findById(logId)).thenReturn(Optional.of(auditLog));
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));

        PlatformAuditLogResponse response = platformAuditLogService.getAuditLogDetail(logId);

        assertThat(response).isNotNull();
        assertThat(response.id()).isEqualTo(logId);
        assertThat(response.action()).isEqualTo(AuditAction.TENANT_LOCK);
        assertThat(response.targetTenantCode()).isEqualTo("trasuatac");
        assertThat(response.reason()).isEqualTo("Vi phạm chính sách thanh toán");
    }

    @Test
    @DisplayName("Xem chi tiết nhật ký kiểm toán ném ngoại lệ khi logId không tồn tại")
    void getAuditLogDetail_NotFound_ThrowsException() {
        when(platformAuditLogRepository.findById(logId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> platformAuditLogService.getAuditLogDetail(logId))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Platform audit log not found");
    }

    @Test
    @DisplayName("Tra cứu lịch sử kiểm toán của một gian hàng thành công")
    void getTenantAuditTrail_Success() {
        when(tenantRepository.existsById(tenantId)).thenReturn(true);

        Pageable pageable = PageRequest.of(0, 10);
        Page<PlatformAuditLog> page = new PageImpl<>(List.of(auditLog), pageable, 1);
        when(platformAuditLogRepository.findAll(any(Specification.class), eq(pageable))).thenReturn(page);
        when(tenantRepository.findAllById(eq(Set.of(tenantId)))).thenReturn(List.of(tenant));

        PageResponse<PlatformAuditLogResponse> response = platformAuditLogService.getTenantAuditTrail(tenantId, pageable);

        assertThat(response).isNotNull();
        assertThat(response.content()).hasSize(1);
        assertThat(response.content().get(0).targetTenantId()).isEqualTo(tenantId);
    }

    @Test
    @DisplayName("Tra cứu lịch sử kiểm toán gian hàng ném ngoại lệ khi tenant không tồn tại")
    void getTenantAuditTrail_TenantNotFound_ThrowsException() {
        when(tenantRepository.existsById(tenantId)).thenReturn(false);

        assertThatThrownBy(() -> platformAuditLogService.getTenantAuditTrail(tenantId, PageRequest.of(0, 10)))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Tenant not found");
    }
}

