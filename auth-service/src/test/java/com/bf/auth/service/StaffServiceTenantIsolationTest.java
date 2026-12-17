package com.bf.auth.service;

import com.bf.auth.device.OwnerActivity;
import com.bf.auth.dto.request.CreateStaffRequest;
import com.bf.auth.dto.response.StaffResponse;
import com.bf.auth.entity.Role;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.UserRole;
import com.bf.auth.entity.enums.StaffRole;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.auth.mapper.StaffMapper;
import com.bf.auth.repository.RoleRepository;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.repository.UserRoleRepository;
import com.bf.auth.service.impl.StaffServiceImpl;
import com.bf.common.multitenancy.TenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Suite kiểm thử cô lập đa khách thuê (Multi-tenancy Isolation Test Suite).
 * Xác thực nghiệp vụ US-02:
 * 1. Username của nhân viên có thể trùng nhau giữa các Tenant khác nhau.
 * 2. Không được phép trùng username trong cùng một Tenant.
 * 3. Kiểm tra hoa thường (case-insensitive) được cô lập theo từng tenant.
 * 4. Ngăn chặn triệt để rò rỉ dữ liệu chéo giữa các cửa hàng (Cross-tenant data leak).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Multi-Tenancy Isolation Test: Cô lập dữ liệu nhân viên giữa các cửa hàng")
class StaffServiceTenantIsolationTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private TenantRepository tenantRepository;

    @Mock
    private RoleRepository roleRepository;

    @Mock
    private UserRoleRepository userRoleRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private JwtTokenService jwtTokenService;

    @Spy
    private StaffMapper staffMapper = Mappers.getMapper(StaffMapper.class);

    @Mock private OwnerActivity activity;
    @InjectMocks
    private StaffServiceImpl staffService;

    private UUID tenantIdA;
    private UUID tenantIdB;
    private Tenant activeTenantA;
    private Tenant activeTenantB;
    private Role cashierRole;

    @BeforeEach
    void setUp() {
        tenantIdA = UUID.randomUUID();
        tenantIdB = UUID.randomUUID();

        activeTenantA = Tenant.builder()
                .id(tenantIdA)
                .tenantCode("trasuatac")
                .tenantName("Trà Sữa Tắc 1986")
                .status(TenantStatus.ACTIVE)
                .build();

        activeTenantB = Tenant.builder()
                .id(tenantIdB)
                .tenantCode("phogiastruyen")
                .tenantName("Phở Gia Truyền Bát Đàn")
                .status(TenantStatus.ACTIVE)
                .build();

        cashierRole = Role.builder()
                .id(UUID.randomUUID())
                .roleCode("CASHIER")
                .roleName("CASHIER")
                .build();
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("TC-01: Cho phép 2 Tenant khác nhau tạo nhân viên có cùng username ('thuong') mà không bị xung đột")
    void tc01_createStaff_shouldAllowIdenticalUsernameAcrossDifferentTenants() {
        TenantContextHolder.setTenantId(tenantIdB);

        CreateStaffRequest requestTenantB = new CreateStaffRequest(
                "thuong",
                "5678",
                "Nguyễn Văn Thương (Quán Phở)",
                StaffRole.CASHIER
        );

        when(tenantRepository.findById(tenantIdB)).thenReturn(Optional.of(activeTenantB));
        when(userRepository.existsByTenantIdAndUsernameIgnoreCase(eq(tenantIdB), eq("thuong"))).thenReturn(false);
        when(passwordEncoder.encode("5678")).thenReturn("bcrypt_hash_pin_5678");

        UUID userIdB = UUID.randomUUID();
        when(userRepository.save(any(User.class))).thenAnswer(invocation -> {
            User u = invocation.getArgument(0);
            u.setId(userIdB);
            return u;
        });

        when(roleRepository.findByRoleCode("CASHIER")).thenReturn(Optional.of(cashierRole));
        when(userRoleRepository.existsByUserIdAndRoleId(userIdB, cashierRole.getId())).thenReturn(false);

        StaffResponse responseB = staffService.createStaff(requestTenantB);

        assertThat(responseB).isNotNull();
        assertThat(responseB.userId()).isEqualTo(userIdB);
        assertThat(responseB.tenantId()).isEqualTo(tenantIdB);
        assertThat(responseB.tenantId()).isNotEqualTo(tenantIdA);
        assertThat(responseB.username()).isEqualTo("thuong");
        assertThat(responseB.roleCode()).isEqualTo("CASHIER");
        assertThat(responseB.status()).isEqualTo(UserStatus.ACTIVE);

        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(userCaptor.capture());
        User savedUser = userCaptor.getValue();
        assertThat(savedUser.getTenantId()).isEqualTo(tenantIdB);
        assertThat(savedUser.getTenantId()).isNotEqualTo(tenantIdA);
        assertThat(savedUser.getUsername()).isEqualTo("thuong");

        verify(userRepository).existsByTenantIdAndUsernameIgnoreCase(eq(tenantIdB), eq("thuong"));
        verify(userRepository, never()).existsByTenantIdAndUsernameIgnoreCase(eq(tenantIdA), any());
    }

    @Test
    @DisplayName("TC-02: Chặn tạo trùng username ('thuong') khi xảy ra trong CÙNG một Tenant (Tenant A)")
    void tc02_createStaff_shouldRejectDuplicateUsernameWithinSameTenant() {
        TenantContextHolder.setTenantId(tenantIdA);

        CreateStaffRequest duplicateRequestTenantA = new CreateStaffRequest(
                "thuong",
                "1111",
                "Trần Thị Thương",
                StaffRole.CASHIER
        );

        when(tenantRepository.findById(tenantIdA)).thenReturn(Optional.of(activeTenantA));
        when(userRepository.existsByTenantIdAndUsernameIgnoreCase(eq(tenantIdA), eq("thuong"))).thenReturn(true);

        assertThatThrownBy(() -> staffService.createStaff(duplicateRequestTenantA))
                .isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("Username 'thuong' is already in use in this store");

        verify(userRepository, never()).save(any(User.class));
        verify(userRoleRepository, never()).save(any(UserRole.class));
        verify(passwordEncoder, never()).encode(any());
    }

    @Test
    @DisplayName("TC-03: Kiểm tra phân biệt hoa thường và cô lập không gian tên (Case-Insensitive per Tenant)")
    void tc03_createStaff_shouldIsolateCaseInsensitiveUsernameChecksPerTenant() {
        TenantContextHolder.setTenantId(tenantIdB);

        CreateStaffRequest requestTenantB = new CreateStaffRequest(
                "thuong",
                "9999",
                "Nhân viên bếp Tenant B",
                StaffRole.CASHIER
        );

        when(tenantRepository.findById(tenantIdB)).thenReturn(Optional.of(activeTenantB));
        when(userRepository.existsByTenantIdAndUsernameIgnoreCase(eq(tenantIdB), eq("thuong"))).thenReturn(false);
        when(passwordEncoder.encode("9999")).thenReturn("bcrypt_hash_pin_9999");

        UUID userIdB = UUID.randomUUID();
        when(userRepository.save(any(User.class))).thenAnswer(invocation -> {
            User u = invocation.getArgument(0);
            u.setId(userIdB);
            return u;
        });

        when(roleRepository.findByRoleCode("CASHIER")).thenReturn(Optional.of(cashierRole));

        StaffResponse response = staffService.createStaff(requestTenantB);

        assertThat(response.tenantId()).isEqualTo(tenantIdB);
        assertThat(response.username()).isEqualTo("thuong");
        verify(userRepository).existsByTenantIdAndUsernameIgnoreCase(eq(tenantIdB), eq("thuong"));
    }

    @Test
    @DisplayName("TC-04: Từ chối thao tác và không làm rò rỉ thông tin khi tenantId không tồn tại trong hệ thống")
    void tc04_createStaff_shouldThrowResourceNotFoundWhenTenantDoesNotExist() {
        UUID nonExistentTenantId = UUID.randomUUID();
        TenantContextHolder.setTenantId(nonExistentTenantId);

        CreateStaffRequest request = new CreateStaffRequest(
                "thuong",
                "1234",
                "Người dùng ẩn danh",
                StaffRole.CASHIER
        );

        when(tenantRepository.findById(nonExistentTenantId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> staffService.createStaff(request))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Store not found with ID: " + nonExistentTenantId);

        verify(userRepository, never()).existsByTenantIdAndUsernameIgnoreCase(any(), any());
        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-05: Chặn tạo nhân viên khi Tenant ở trạng thái INACTIVE (Bị tạm ngưng hoạt động)")
    void tc05_createStaff_shouldThrowBadRequestWhenTenantIsInactive() {
        TenantContextHolder.setTenantId(tenantIdB);

        Tenant inactiveTenantB = Tenant.builder()
                .id(tenantIdB)
                .tenantCode("phogiastruyen")
                .tenantName("Phở Gia Truyền")
                .status(TenantStatus.INACTIVE)
                .build();

        CreateStaffRequest request = new CreateStaffRequest(
                "thuong",
                "1234",
                "Nhân viên mới",
                StaffRole.CASHIER
        );

        when(tenantRepository.findById(tenantIdB)).thenReturn(Optional.of(inactiveTenantB));

        assertThatThrownBy(() -> staffService.createStaff(request))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Store is not active. Cannot add staff members.");

        verify(userRepository, never()).existsByTenantIdAndUsernameIgnoreCase(any(), any());
        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-06: Đảm bảo thực thể User được lưu vào DB phải có tenantId khớp chính xác 100% với context tenantId")
    void tc06_createStaff_shouldEnsureSavedUserMatchesTargetTenantIdExactly() {
        TenantContextHolder.setTenantId(tenantIdA);

        CreateStaffRequest request = new CreateStaffRequest(
                "nhanvien1",
                "4321",
                "Lê Văn Một",
                StaffRole.CASHIER
        );

        when(tenantRepository.findById(tenantIdA)).thenReturn(Optional.of(activeTenantA));
        when(userRepository.existsByTenantIdAndUsernameIgnoreCase(eq(tenantIdA), eq("nhanvien1"))).thenReturn(false);
        when(passwordEncoder.encode("4321")).thenReturn("bcrypt_4321");

        UUID generatedUserId = UUID.randomUUID();
        when(userRepository.save(any(User.class))).thenAnswer(invocation -> {
            User u = invocation.getArgument(0);
            u.setId(generatedUserId);
            return u;
        });

        when(roleRepository.findByRoleCode("CASHIER")).thenReturn(Optional.of(cashierRole));

        StaffResponse response = staffService.createStaff(request);

        assertThat(response.tenantId()).isEqualTo(tenantIdA);
        assertThat(response.tenantId()).isNotEqualTo(tenantIdB);

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        assertThat(captor.getValue().getTenantId()).isEqualTo(tenantIdA);
    }
}
