package com.bf.auth.service;

import com.bf.auth.dto.request.CreateStoreRequest;
import com.bf.auth.dto.request.RegisterAccountRequest;
import com.bf.auth.dto.response.CreateStoreResponse;
import com.bf.auth.dto.response.RegisterAccountResponse;
import com.bf.auth.entity.Branch;
import com.bf.auth.entity.Role;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.UserRole;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.mapper.TenantRegistrationMapper;
import com.bf.auth.repository.BranchRepository;
import com.bf.auth.repository.RoleRepository;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.repository.UserRoleRepository;
import com.bf.auth.service.impl.TenantRegistrationServiceImpl;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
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
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TenantRegistrationServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private TenantRepository tenantRepository;

    @Mock
    private RoleRepository roleRepository;

    @Mock
    private UserRoleRepository userRoleRepository;

    @Mock
    private BranchRepository branchRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Spy
    private TenantRegistrationMapper tenantRegistrationMapper = Mappers.getMapper(TenantRegistrationMapper.class);

    @InjectMocks
    private TenantRegistrationServiceImpl tenantRegistrationService;

    private RegisterAccountRequest registerAccountRequest;
    private CreateStoreRequest createStoreRequest;
    private UUID sampleUserId;
    private UUID sampleTenantId;
    private UUID sampleRoleId;

    @BeforeEach
    void setUp() {
        sampleUserId = UUID.randomUUID();
        sampleTenantId = UUID.randomUUID();
        sampleRoleId = UUID.randomUUID();

        registerAccountRequest = new RegisterAccountRequest(
                "Nguyễn Văn A",
                "0901234567",
                "owner@trasuatac.com"
        );

        createStoreRequest = new CreateStoreRequest(
                sampleUserId,
                "Trà Sữa Tắc 1986",
                "trasuatac",
                "secretpassword"
        );
    }

    @Test
    @DisplayName("Step 1: Should register owner account successfully with PENDING_STORE status")
    void registerAccount_Success() {
        when(userRepository.existsByEmail("owner@trasuatac.com")).thenReturn(false);
        when(userRepository.existsByPhone("0901234567")).thenReturn(false);

        User savedUser = User.builder()
                .id(sampleUserId)
                .username("owner@trasuatac.com")
                .email("owner@trasuatac.com")
                .phone("0901234567")
                .fullName("Nguyễn Văn A")
                .status(UserStatus.PENDING_STORE)
                .build();
        when(userRepository.save(any(User.class))).thenReturn(savedUser);

        RegisterAccountResponse response = tenantRegistrationService.registerAccount(registerAccountRequest);

        assertThat(response).isNotNull();
        assertThat(response.userId()).isEqualTo(sampleUserId);
        assertThat(response.email()).isEqualTo("owner@trasuatac.com");
        assertThat(response.phone()).isEqualTo("0901234567");
        assertThat(response.fullName()).isEqualTo("Nguyễn Văn A");
        assertThat(response.status()).isEqualTo(UserStatus.PENDING_STORE);

        verify(userRepository, times(1)).save(any(User.class));
    }

    @Test
    @DisplayName("Step 1: Should throw DuplicateResourceException if email is already taken")
    void registerAccount_DuplicateEmail() {
        when(userRepository.existsByEmail("owner@trasuatac.com")).thenReturn(true);

        assertThatThrownBy(() -> tenantRegistrationService.registerAccount(registerAccountRequest))
                .isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("Email 'owner@trasuatac.com' is already registered");

        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    @DisplayName("Step 1: Should throw DuplicateResourceException if phone is already taken")
    void registerAccount_DuplicatePhone() {
        when(userRepository.existsByEmail("owner@trasuatac.com")).thenReturn(false);
        when(userRepository.existsByPhone("0901234567")).thenReturn(true);

        assertThatThrownBy(() -> tenantRegistrationService.registerAccount(registerAccountRequest))
                .isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("Phone number '0901234567' is already registered");

        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    @DisplayName("Step 2: Should create store and activate owner account successfully")
    void createStore_Success() {
        User pendingUser = User.builder()
                .id(sampleUserId)
                .username("owner@trasuatac.com")
                .email("owner@trasuatac.com")
                .fullName("Nguyễn Văn A")
                .status(UserStatus.PENDING_STORE)
                .build();
        when(userRepository.findById(sampleUserId)).thenReturn(Optional.of(pendingUser));
        when(tenantRepository.existsByTenantCode("trasuatac")).thenReturn(false);

        Tenant savedTenant = Tenant.builder()
                .id(sampleTenantId)
                .tenantCode("trasuatac")
                .tenantName("Trà Sữa Tắc 1986")
                .status(TenantStatus.ACTIVE)
                .build();
        when(tenantRepository.save(any(Tenant.class))).thenReturn(savedTenant);

        when(passwordEncoder.encode("secretpassword")).thenReturn("hashed_password_123");

        User updatedUser = User.builder()
                .id(sampleUserId)
                .tenantId(sampleTenantId)
                .username("owner@trasuatac.com")
                .email("owner@trasuatac.com")
                .fullName("Nguyễn Văn A")
                .roleCode("OWNER")
                .status(UserStatus.ACTIVE)
                .build();
        when(userRepository.save(any(User.class))).thenReturn(updatedUser);

        Role ownerRole = Role.builder()
                .id(sampleRoleId)
                .roleCode("OWNER")
                .roleName("Store Owner")
                .build();
        when(roleRepository.findByRoleCode("OWNER")).thenReturn(Optional.of(ownerRole));
        when(userRoleRepository.existsByUserIdAndRoleId(sampleUserId, sampleRoleId)).thenReturn(false);

        CreateStoreResponse response = tenantRegistrationService.createStore(createStoreRequest);

        assertThat(response).isNotNull();
        assertThat(response.tenantId()).isEqualTo(sampleTenantId);
        assertThat(response.tenantCode()).isEqualTo("trasuatac");
        assertThat(response.storeName()).isEqualTo("Trà Sữa Tắc 1986");
        assertThat(response.roleCode()).isEqualTo("OWNER");
        assertThat(response.userStatus()).isEqualTo(UserStatus.ACTIVE);

        verify(tenantRepository, times(1)).save(any(Tenant.class));
        verify(branchRepository, times(1)).save(any(Branch.class));
        verify(userRepository, times(1)).save(any(User.class));
        verify(userRoleRepository, times(1)).save(any());
    }

    @Test
    @DisplayName("Step 2: Should throw ResourceNotFoundException if user ID does not exist")
    void createStore_UserNotFound() {
        when(userRepository.findById(sampleUserId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> tenantRegistrationService.createStore(createStoreRequest))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("User not found with ID");

        verify(tenantRepository, never()).save(any(Tenant.class));
    }

    @Test
    @DisplayName("Step 2: Should throw DuplicateResourceException if tenant code is already used")
    void createStore_DuplicateTenantCode() {
        User pendingUser = User.builder().id(sampleUserId).build();
        when(userRepository.findById(sampleUserId)).thenReturn(Optional.of(pendingUser));
        when(tenantRepository.existsByTenantCode("trasuatac")).thenReturn(true);

        assertThatThrownBy(() -> tenantRegistrationService.createStore(createStoreRequest))
                .isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("Tenant code 'trasuatac' is already in use");

        verify(tenantRepository, never()).save(any(Tenant.class));
    }

    @Test
    @DisplayName("Step 2: Should allow existing active owner to create a second store linked to ownerId")
    void createStore_SecondStore_Success() {
        UUID secondTenantId = UUID.randomUUID();
        User activeOwner = User.builder()
                .id(sampleUserId)
                .tenantId(sampleTenantId)
                .username("owner@trasuatac.com")
                .email("owner@trasuatac.com")
                .passwordHash("hashed_existing_password")
                .fullName("Nguyễn Văn A")
                .roleCode("OWNER")
                .status(UserStatus.ACTIVE)
                .build();

        CreateStoreRequest secondStoreRequest = new CreateStoreRequest(
                sampleUserId,
                "Trà Sữa Tắc Chi Nhánh 2",
                "trasuatac-cn2",
                "secretpassword"
        );

        when(userRepository.findById(sampleUserId)).thenReturn(Optional.of(activeOwner));
        when(tenantRepository.existsByTenantCode("trasuatac-cn2")).thenReturn(false);

        Tenant secondTenant = Tenant.builder()
                .id(secondTenantId)
                .tenantCode("trasuatac-cn2")
                .tenantName("Trà Sữa Tắc Chi Nhánh 2")
                .ownerId(sampleUserId)
                .status(TenantStatus.ACTIVE)
                .build();
        when(tenantRepository.save(any(Tenant.class))).thenReturn(secondTenant);
        when(userRepository.save(any(User.class))).thenReturn(activeOwner);

        Role ownerRole = Role.builder()
                .id(sampleRoleId)
                .roleCode("OWNER")
                .roleName("Store Owner")
                .build();
        when(roleRepository.findByRoleCode("OWNER")).thenReturn(Optional.of(ownerRole));
        when(userRoleRepository.existsByUserIdAndRoleId(sampleUserId, sampleRoleId)).thenReturn(true);

        CreateStoreResponse response = tenantRegistrationService.createStore(secondStoreRequest);

        assertThat(response).isNotNull();
        assertThat(response.tenantId()).isEqualTo(secondTenantId);
        assertThat(response.tenantCode()).isEqualTo("trasuatac-cn2");
        assertThat(response.ownerId()).isEqualTo(sampleUserId);
        assertThat(response.userStatus()).isEqualTo(UserStatus.ACTIVE);

        verify(tenantRepository, times(1)).save(any(Tenant.class));
        verify(branchRepository, times(1)).save(any(Branch.class));
        verify(passwordEncoder, never()).encode(any()); // Existing password preserved
    }
}
