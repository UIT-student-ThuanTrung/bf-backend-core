package com.bf.auth.service;

import com.bf.auth.entity.BranchPaymentSettings;
import org.mockito.Mockito;
import org.assertj.core.api.Assertions;
import com.bf.auth.dto.request.StaffControl;
import com.bf.auth.device.OwnerActivity;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bf.auth.dto.request.AssignStaffBranchRequest;
import com.bf.auth.dto.request.CreateStaffRequest;
import com.bf.auth.dto.request.StaffLoginRequest;
import com.bf.auth.dto.response.StaffLoginResponse;
import com.bf.auth.dto.response.StaffResponse;
import com.bf.auth.entity.Role;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.UserRole;
import com.bf.auth.entity.enums.StaffRole;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.mapper.StaffMapper;
import com.bf.auth.entity.Branch;
import com.bf.auth.repository.BranchRepository;
import com.bf.auth.repository.RoleRepository;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.repository.UserRoleRepository;
import com.bf.auth.service.impl.StaffServiceImpl;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.exception.UnauthorizedException;
import com.bf.common.multitenancy.TenantContextHolder;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@ExtendWith(MockitoExtension.class)
class StaffServiceTest {

    @Mock private UserRepository userRepository;

    @Mock private TenantRepository tenantRepository;

    @Mock private RoleRepository roleRepository;

    @Mock private UserRoleRepository userRoleRepository;

    @Mock private BranchRepository branchRepository;

    @Mock private PasswordEncoder passwordEncoder;

    @Mock private JwtTokenService jwtTokenService;

    @Mock private StaffLoginAttemptService loginAttempts;

    @Mock private StaffSessionService sessions;

    @Spy private StaffMapper staffMapper = Mappers.getMapper(StaffMapper.class);

    @Mock private OwnerActivity activity;
    @Mock private AccessRevocationStore revocations;
    @Mock private BranchPaymentReader paymentReader;
    @InjectMocks private StaffServiceImpl staffService;

    private UUID sampleTenantId;
    private UUID sampleUserId;
    private UUID sampleRoleId;
    private CreateStaffRequest createStaffRequest;
    private Tenant activeTenant;

    @Test
    void currentBranchUsesOnlyAuthenticatedScope() {
        UUID id = UUID.randomUUID();
        TenantContextHolder.setBranchId(id);
        Branch branch = new Branch();
        branch.setName("Bình Thạnh");
        branch.setStatus("ACTIVE");
        when(branchRepository.findByIdAndTenantId(id, sampleTenantId)).thenReturn(Optional.of(branch));
        branch.setAddress("Số 1");
        branch.setPhone("123");
        setAuthentication("ROLE_KITCHEN");
        assertThat(staffService.currentBranch().address()).isNull();
        setAuthentication("ROLE_WAITER");
        assertThat(staffService.currentBranch().phone()).isNull();
        assertThat(staffService.currentBranch().vietQrReady()).isNull();
        setAuthentication("ROLE_CASHIER");
        BranchPaymentSettings settings = new BranchPaymentSettings();
        when(paymentReader.read(sampleTenantId, id)).thenReturn(Optional.of(settings));
        assertThat(staffService.currentBranch().vietQrReady()).isFalse();
        settings.setVietQrEnabled(true);
        assertThat(staffService.currentBranch().vietQrReady()).isFalse();
        settings.setVietQrVerifiedAt(Instant.now());
        assertThat(staffService.currentBranch().vietQrReady()).isTrue();
        assertThat(staffService.currentBranch().phone()).isEqualTo("123");
        assertThat(staffService.currentBranch().name()).isEqualTo("Bình Thạnh");
        TenantContextHolder.setTenantId(UUID.randomUUID());
        assertThatThrownBy(() -> staffService.currentBranch()).isInstanceOf(AccessDeniedException.class);
    }

    @BeforeEach
    void setUp() {
        sampleTenantId = UUID.randomUUID();
        TenantContextHolder.setTenantId(sampleTenantId);
        sampleUserId = UUID.randomUUID();
        sampleRoleId = UUID.randomUUID();

        createStaffRequest =
                new CreateStaffRequest("thuong", "1234", "Nguyễn Thị Thương", StaffRole.CASHIER);

        activeTenant =
                Tenant.builder()
                        .id(sampleTenantId)
                        .tenantCode("trasuatac")
                        .tenantName("Trà Sữa Tắc 1986")
                        .status(TenantStatus.ACTIVE)
                        .build();
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("Should create staff member successfully with BCrypt hashed PIN")
    void createStaff_Success() {
        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.of(activeTenant));
        when(userRepository.existsByTenantIdAndUsernameIgnoreCase(eq(sampleTenantId), eq("thuong")))
                .thenReturn(false);
        when(passwordEncoder.encode("1234")).thenReturn("hashed_pin_bcrypt_1234");

        User savedUser =
                User.builder()
                        .id(sampleUserId)
                        .tenantId(sampleTenantId)
                        .username("thuong")
                        .passwordHash("hashed_pin_bcrypt_1234")
                        .fullName("Nguyễn Thị Thương")
                        .roleCode("CASHIER")
                        .status(UserStatus.ACTIVE)
                        .createdAt(Instant.now())
                        .build();
        when(userRepository.save(any(User.class))).thenReturn(savedUser);

        Role cashierRole =
                Role.builder().id(sampleRoleId).roleCode("CASHIER").roleName("CASHIER").build();
        when(roleRepository.findByRoleCode("CASHIER")).thenReturn(Optional.of(cashierRole));
        when(userRoleRepository.existsByUserIdAndRoleId(sampleUserId, sampleRoleId))
                .thenReturn(false);

        StaffResponse response = staffService.createStaff(createStaffRequest);

        assertThat(response).isNotNull();
        assertThat(response.userId()).isEqualTo(sampleUserId);
        assertThat(response.tenantId()).isEqualTo(sampleTenantId);
        assertThat(response.username()).isEqualTo("thuong");
        assertThat(response.fullName()).isEqualTo("Nguyễn Thị Thương");
        assertThat(response.roleCode()).isEqualTo("CASHIER");
        assertThat(response.status()).isEqualTo(UserStatus.ACTIVE);

        verify(passwordEncoder, times(1)).encode("1234");
        verify(userRepository, times(1)).save(any(User.class));
        verify(userRoleRepository, times(1)).save(any(UserRole.class));
    }

    @Test
    @DisplayName("Should throw DuplicateResourceException if username already exists in same store")
    void createStaff_DuplicateUsername() {
        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.of(activeTenant));
        when(userRepository.existsByTenantIdAndUsernameIgnoreCase(eq(sampleTenantId), eq("thuong")))
                .thenReturn(true);

        assertThatThrownBy(() -> staffService.createStaff(createStaffRequest))
                .isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("Username 'thuong' is already in use in this store");

        verify(userRepository, never()).save(any(User.class));
        verify(passwordEncoder, never()).encode(any());
    }

    @Test
    @DisplayName("Should throw ResourceNotFoundException if tenant does not exist")
    void createStaff_TenantNotFound() {
        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> staffService.createStaff(createStaffRequest))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Store not found with ID");

        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    @DisplayName("Should throw BadRequestException if store is inactive")
    void createStaff_TenantInactive() {
        Tenant inactiveTenant =
                Tenant.builder().id(sampleTenantId).status(TenantStatus.INACTIVE).build();
        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.of(inactiveTenant));

        assertThatThrownBy(() -> staffService.createStaff(createStaffRequest))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Store is not active");

        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    @DisplayName(
            "US-02 [Staff Login]: Should authenticate successfully with correct username and PIN")
    void loginStaff_Success() {
        StaffLoginRequest loginRequest = new StaffLoginRequest("thuong", "1234");
        User staff =
                User.builder()
                        .id(sampleUserId)
                        .tenantId(sampleTenantId)
                        .username("thuong")
                        .passwordHash("$2a$10$hashedPin1234")
                        .fullName("Nguyễn Thị Thương")
                        .roleCode("CASHIER")
                        .status(UserStatus.ACTIVE)
                        .createdAt(Instant.now())
                        .build();

        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.of(activeTenant));
        when(userRepository.lockStaffLogin(sampleTenantId, "thuong"))
                .thenReturn(Optional.of(staff));
        when(passwordEncoder.matches("1234", "$2a$10$hashedPin1234")).thenReturn(true);
        StaffLoginResponse issued =
                staffMapper
                        .toStaffLoginResponse(staff, "mock.rsa256.jwt.token", "Bearer", 900L)
                        .withRefresh("test-refresh", Instant.now().plusSeconds(28800));
        when(sessions.issue(staff, sampleTenantId)).thenReturn(issued);

        StaffLoginResponse response = staffService.loginStaff(loginRequest);

        assertThat(response).isNotNull();
        assertThat(response.userId()).isEqualTo(sampleUserId);
        assertThat(response.tenantId()).isEqualTo(sampleTenantId);
        assertThat(response.username()).isEqualTo("thuong");
        assertThat(response.fullName()).isEqualTo("Nguyễn Thị Thương");
        assertThat(response.roleCode()).isEqualTo("CASHIER");
        assertThat(response.status()).isEqualTo(UserStatus.ACTIVE);
        assertThat(response.authenticatedAt()).isNotNull();
        assertThat(response.accessToken()).isEqualTo("mock.rsa256.jwt.token");
        assertThat(response.tokenType()).isEqualTo("Bearer");
        assertThat(response.expiresIn()).isEqualTo(900L);
        assertThat(response.refreshToken()).isEqualTo("test-refresh");
    }

    @Test
    @DisplayName(
            "US-02 [Staff Login]: Should throw ResourceNotFoundException when tenant does not"
                    + " exist")
    void loginStaff_TenantNotFound() {
        StaffLoginRequest loginRequest = new StaffLoginRequest("thuong", "1234");
        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> staffService.loginStaff(loginRequest))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Store not found with ID");
    }

    @Test
    @DisplayName("US-02 [Staff Login]: Should throw BadRequestException when tenant is inactive")
    void loginStaff_TenantInactive() {
        StaffLoginRequest loginRequest = new StaffLoginRequest("thuong", "1234");
        Tenant inactiveTenant =
                Tenant.builder().id(sampleTenantId).status(TenantStatus.INACTIVE).build();
        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.of(inactiveTenant));

        assertThatThrownBy(() -> staffService.loginStaff(loginRequest))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Store is not active");
    }

    @Test
    @DisplayName(
            "US-02 [Staff Login]: Should throw UnauthorizedException when username does not exist")
    void loginStaff_UserNotFound() {
        StaffLoginRequest loginRequest = new StaffLoginRequest("nonexistent", "1234");
        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.of(activeTenant));
        when(userRepository.lockStaffLogin(sampleTenantId, "nonexistent"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> staffService.loginStaff(loginRequest))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessage("Invalid username or PIN");
    }

    @Test
    @DisplayName("US-02 [Staff Login]: Should throw UnauthorizedException when staff is inactive")
    void loginStaff_UserInactive() {
        StaffLoginRequest loginRequest = new StaffLoginRequest("thuong", "1234");
        User inactiveStaff =
                User.builder()
                        .id(sampleUserId)
                        .tenantId(sampleTenantId)
                        .username("thuong")
                        .passwordHash("$2a$10$hashedPin1234")
                        .status(UserStatus.INACTIVE)
                        .build();

        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.of(activeTenant));
        when(userRepository.lockStaffLogin(sampleTenantId, "thuong"))
                .thenReturn(Optional.of(inactiveStaff));

        assertThatThrownBy(() -> staffService.loginStaff(loginRequest))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessage("Invalid username or PIN");

        verify(passwordEncoder, never()).matches(any(), any());
    }

    @Test
    @DisplayName("US-02 [Staff Login]: Should throw UnauthorizedException when PIN does not match")
    void loginStaff_WrongPin() {
        StaffLoginRequest loginRequest = new StaffLoginRequest("thuong", "9999");
        User staff =
                User.builder()
                        .id(sampleUserId)
                        .tenantId(sampleTenantId)
                        .username("thuong")
                        .passwordHash("$2a$10$hashedPin1234")
                        .status(UserStatus.ACTIVE)
                        .build();

        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.of(activeTenant));
        when(userRepository.lockStaffLogin(sampleTenantId, "thuong"))
                .thenReturn(Optional.of(staff));
        assertThatThrownBy(() -> staffService.loginStaff(loginRequest))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessage("Invalid username or PIN");
    }

    @Test
    @DisplayName(
            "US-02 [Branch Assignment]: Owner creating Manager without branchId must throw"
                    + " BadRequestException")
    void createStaff_OwnerCreatesManagerWithoutBranch_ThrowsBadRequest() {
        setAuthentication("ROLE_OWNER");
        CreateStaffRequest managerRequest =
                new CreateStaffRequest(
                        "manager1", "1234", "Trưởng Chi Nhánh", StaffRole.MANAGER, null);

        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.of(activeTenant));
        when(userRepository.existsByTenantIdAndUsernameIgnoreCase(sampleTenantId, "manager1"))
                .thenReturn(false);

        assertThatThrownBy(() -> staffService.createStaff(managerRequest))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Branch ID is required when creating a Manager account");
    }

    @Test
    @DisplayName("US-02 [Branch Assignment]: Manager creating staff auto-assigns manager's branch")
    void createStaff_ManagerAutoAssignsBranch() {
        UUID branchId = UUID.randomUUID();
        setAuthentication("ROLE_MANAGER");
        TenantContextHolder.setBranchId(branchId);

        CreateStaffRequest staffReq =
                new CreateStaffRequest("kitchen1", "1234", "Đầu Bếp", StaffRole.KITCHEN);

        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.of(activeTenant));
        when(userRepository.existsByTenantIdAndUsernameIgnoreCase(sampleTenantId, "kitchen1"))
                .thenReturn(false);
        when(passwordEncoder.encode("1234")).thenReturn("hashed1234");
        when(userRepository.save(any(User.class)))
                .thenAnswer(
                        inv -> {
                            User u = inv.getArgument(0);
                            u.setId(UUID.randomUUID());
                            return u;
                        });
        when(roleRepository.findByRoleCode("KITCHEN"))
                .thenReturn(
                        Optional.of(Role.builder().id(sampleRoleId).roleCode("KITCHEN").build()));
        when(userRoleRepository.existsByUserIdAndRoleId(any(), eq(sampleRoleId))).thenReturn(false);

        StaffResponse res = staffService.createStaff(staffReq);

        assertThat(res).isNotNull();
        assertThat(res.branchId()).isEqualTo(branchId);
    }

    @Test
    @DisplayName(
            "US-02 [Branch Assignment]: Manager attempting to create another Manager must throw"
                    + " AccessDeniedException")
    void createStaff_ManagerCreatesAnotherManager_ThrowsAccessDenied() {
        setAuthentication("ROLE_MANAGER");
        CreateStaffRequest managerReq =
                new CreateStaffRequest("submanager", "1234", "Quản Lý 2", StaffRole.MANAGER);

        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.of(activeTenant));
        when(userRepository.existsByTenantIdAndUsernameIgnoreCase(sampleTenantId, "submanager"))
                .thenReturn(false);

        assertThatThrownBy(() -> staffService.createStaff(managerReq))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining(
                        "Managers are not authorized to create other manager accounts");
    }

    @Test
    @DisplayName(
            "US-02 [Branch Assignment]: Manager assigns staff to branch auto-uses manager's branch")
    void assignBranch_ManagerAssignsToStaff() {
        UUID branchId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        setAuthentication("ROLE_MANAGER");
        TenantContextHolder.setBranchId(branchId);

        User existingStaff =
                User.builder()
                        .id(staffId)
                        .tenantId(sampleTenantId)
                        .username("waiter1")
                        .fullName("Bồi Bàn")
                        .roleCode("WAITER")
                        .status(UserStatus.ACTIVE)
                        .build();

        when(userRepository.findById(staffId)).thenReturn(Optional.of(existingStaff));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        StaffResponse res = staffService.assignBranch(staffId, new AssignStaffBranchRequest(null));

        assertThat(res).isNotNull();
        assertThat(res.branchId()).isEqualTo(branchId);
    }

    @Test
    @DisplayName("US-02 [List Staffs]: Owner retrieves all staffs in current tenant")
    void listStaffs_OwnerReturnsTenantStaffs() {
        setAuthentication("ROLE_OWNER");
        UUID branchId = UUID.randomUUID();
        User staff =
                User.builder()
                        .id(sampleUserId)
                        .tenantId(sampleTenantId)
                        .branchId(branchId)
                        .username("thuan_2006")
                        .fullName("Nguyễn Văn Thuận")
                        .roleCode("CASHIER")
                        .status(UserStatus.ACTIVE)
                        .build();

        Instant lockedUntil = Instant.now().plusSeconds(300);
        when(userRepository.findAllByTenantIdAndRoleCodeInOrderByCreatedAtDesc(
                        eq(sampleTenantId), any()))
                .thenReturn(List.of(staff));
        when(loginAttempts.findActiveLocks(sampleTenantId))
                .thenReturn(Map.of("thuan_2006", lockedUntil));

        List<StaffResponse> results = staffService.listStaffs();

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().username()).isEqualTo("thuan_2006");
        assertThat(results.getFirst().branchId()).isEqualTo(branchId);
        assertThat(results.getFirst().pinLocked()).isTrue();
        assertThat(results.getFirst().pinLockedUntil()).isEqualTo(lockedUntil);
    }

    @Test
    @DisplayName("US-02 [List Staffs]: Manager retrieves only staffs in own branch")
    void listStaffs_ManagerReturnsOwnBranchStaffs() {
        UUID branchId = UUID.randomUUID();
        setAuthentication("ROLE_MANAGER");
        TenantContextHolder.setBranchId(branchId);

        User staff =
                User.builder()
                        .id(sampleUserId)
                        .tenantId(sampleTenantId)
                        .branchId(branchId)
                        .username("kitchen_01")
                        .fullName("Đầu Bếp")
                        .roleCode("KITCHEN")
                        .status(UserStatus.ACTIVE)
                        .build();

        when(userRepository.findAllByTenantIdAndBranchIdAndRoleCodeInOrderByCreatedAtDesc(
                        eq(sampleTenantId), eq(branchId), any()))
                .thenReturn(List.of(staff));
        when(loginAttempts.findActiveLocks(sampleTenantId)).thenReturn(Map.of());

        List<StaffResponse> results = staffService.listStaffs();

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().username()).isEqualTo("kitchen_01");
        assertThat(results.getFirst().pinLocked()).isFalse();
        verify(userRepository, never())
                .findAllByTenantIdAndRoleCodeInOrderByCreatedAtDesc(any(), any());
    }

    private void setAuthentication(String role) {
        String authority = role.startsWith("ROLE_") ? role : "ROLE_" + role;
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(
                                UUID.randomUUID().toString(),
                                null,
                                List.of(new SimpleGrantedAuthority(authority))));
    }

    @Test
    void ownerCanLockAndRestoreStaffWithoutDeletingHistory() {
        var staff = User.builder().id(sampleUserId).tenantId(sampleTenantId)
                .roleCode("CASHIER").status(UserStatus.ACTIVE).build();
        when(userRepository.lockById(sampleUserId)).thenReturn(Optional.of(staff));

        staffService.control(sampleUserId, new StaffControl(
                StaffControl.Action.LOCK, null));
        assertThat(staff.getStatus()).isEqualTo(UserStatus.LOCKED);
        Mockito.verify(revocations).revokeUser(sampleUserId);
        staffService.control(sampleUserId, new StaffControl(
                StaffControl.Action.RESTORE, null));
        assertThat(staff.getStatus()).isEqualTo(UserStatus.ACTIVE);
        Mockito.verify(revocations, Mockito.times(2)).revokeUser(sampleUserId);
    }

    @Test
    void cannotLockOwnerOrForeignStaff() {
        for (var staff : List.of(
                User.builder().tenantId(sampleTenantId).roleCode("OWNER").build(),
                User.builder().tenantId(UUID.randomUUID()).roleCode("CASHIER").build())) {
            when(userRepository.lockById(sampleUserId)).thenReturn(Optional.of(staff));
            Assertions.assertThatThrownBy(() -> staffService.control(
                    sampleUserId, new StaffControl(
                            StaffControl.Action.LOCK, null)))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
        Mockito.verifyNoInteractions(revocations);
    }

    @Test
    void temporaryPinRequiresRotationBeforeIssuingASession() {
        var staff = User.builder().id(sampleUserId).tenantId(sampleTenantId).username("thuong")
                .passwordHash("previous").roleCode("CASHIER").status(UserStatus.ACTIVE).build();
        when(userRepository.lockById(sampleUserId)).thenReturn(Optional.of(staff));
        when(passwordEncoder.encode("8234")).thenReturn("temporary");
        staffService.control(sampleUserId, new StaffControl(
                StaffControl.Action.RESET_PIN, "8234"));
        assertThat(staff.getPasswordHash()).isEqualTo("{staff-temporary}temporary");
        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.of(activeTenant));
        when(userRepository.lockStaffLogin(sampleTenantId, "thuong")).thenReturn(Optional.of(staff));
        when(passwordEncoder.matches("8234", "temporary")).thenReturn(true);
        Assertions.assertThatThrownBy(
                () -> staffService.loginStaff(new StaffLoginRequest("thuong", "8234")))
                .isInstanceOf(BadRequestException.class);
        Mockito.verifyNoInteractions(sessions);
        when(passwordEncoder.encode("7351")).thenReturn("rotated");
        staffService.loginStaff(new StaffLoginRequest("thuong", "8234", "7351"));
        assertThat(staff.getPasswordHash()).isEqualTo("rotated");
        Mockito.verify(sessions).issue(staff, sampleTenantId);
        Mockito.verify(sessions).recordPinChange(sampleTenantId, sampleUserId);
    }

    @Test
    void displayNamesRequireBranchAndOnlyExposeLocalEmployees() {
        assertThatThrownBy(staffService::branchNames).isInstanceOf(AccessDeniedException.class);
        UUID branch = UUID.randomUUID();
        TenantContextHolder.setBranchId(branch);
        var local = User.builder().tenantId(sampleTenantId).branchId(branch)
                .id(sampleUserId).fullName("An").build();
        var other = User.builder().tenantId(sampleTenantId).branchId(UUID.randomUUID())
                .id(UUID.randomUUID()).fullName("Other").build();
        when(userRepository.findAllByTenantIdAndBranchIdAndRoleCodeInOrderByCreatedAtDesc(
                eq(sampleTenantId), eq(branch), any())).thenReturn(List.of(local, other));
        assertThat(staffService.branchNames()).extracting("fullName").containsExactly("An");
    }
}
