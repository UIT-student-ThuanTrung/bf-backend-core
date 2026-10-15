package com.bf.auth.service;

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
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.exception.UnauthorizedException;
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
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class StaffServiceTest {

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

    @InjectMocks
    private StaffServiceImpl staffService;


    private UUID sampleTenantId;
    private UUID sampleUserId;
    private UUID sampleRoleId;
    private CreateStaffRequest createStaffRequest;
    private Tenant activeTenant;

    @BeforeEach
    void setUp() {
        sampleTenantId = UUID.randomUUID();
        TenantContextHolder.setTenantId(sampleTenantId);
        sampleUserId = UUID.randomUUID();
        sampleRoleId = UUID.randomUUID();

        createStaffRequest = new CreateStaffRequest(
                "thuong",
                "1234",
                "Nguyễn Thị Thương",
                StaffRole.CASHIER
        );

        activeTenant = Tenant.builder()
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
        when(userRepository.existsByTenantIdAndUsernameIgnoreCase(eq(sampleTenantId), eq("thuong"))).thenReturn(false);
        when(passwordEncoder.encode("1234")).thenReturn("hashed_pin_bcrypt_1234");

        User savedUser = User.builder()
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

        Role cashierRole = Role.builder()
                .id(sampleRoleId)
                .roleCode("CASHIER")
                .roleName("CASHIER")
                .build();
        when(roleRepository.findByRoleCode("CASHIER")).thenReturn(Optional.of(cashierRole));
        when(userRoleRepository.existsByUserIdAndRoleId(sampleUserId, sampleRoleId)).thenReturn(false);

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
        when(userRepository.existsByTenantIdAndUsernameIgnoreCase(eq(sampleTenantId), eq("thuong"))).thenReturn(true);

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
        Tenant inactiveTenant = Tenant.builder()
                .id(sampleTenantId)
                .status(TenantStatus.INACTIVE)
                .build();
        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.of(inactiveTenant));

        assertThatThrownBy(() -> staffService.createStaff(createStaffRequest))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Store is not active");

        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    @DisplayName("US-02 [Staff Login]: Should authenticate successfully with correct username and PIN")
    void loginStaff_Success() {
        StaffLoginRequest loginRequest = new StaffLoginRequest("thuong", "1234");
        User staff = User.builder()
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
        when(userRepository.findByTenantIdAndUsernameIgnoreCase(sampleTenantId, "thuong")).thenReturn(Optional.of(staff));
        when(passwordEncoder.matches("1234", "$2a$10$hashedPin1234")).thenReturn(true);
        when(jwtTokenService.generateStaffToken(staff, sampleTenantId)).thenReturn("mock.rsa256.jwt.token");
        when(jwtTokenService.getExpirationSeconds()).thenReturn(28800L);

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
        assertThat(response.expiresIn()).isEqualTo(28800L);
    }


    @Test
    @DisplayName("US-02 [Staff Login]: Should throw ResourceNotFoundException when tenant does not exist")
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
        Tenant inactiveTenant = Tenant.builder()
                .id(sampleTenantId)
                .status(TenantStatus.INACTIVE)
                .build();
        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.of(inactiveTenant));

        assertThatThrownBy(() -> staffService.loginStaff(loginRequest))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Store is not active");
    }

    @Test
    @DisplayName("US-02 [Staff Login]: Should throw UnauthorizedException when username does not exist")
    void loginStaff_UserNotFound() {
        StaffLoginRequest loginRequest = new StaffLoginRequest("nonexistent", "1234");
        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.of(activeTenant));
        when(userRepository.findByTenantIdAndUsernameIgnoreCase(sampleTenantId, "nonexistent")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> staffService.loginStaff(loginRequest))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessage("Invalid username or PIN");
    }

    @Test
    @DisplayName("US-02 [Staff Login]: Should throw UnauthorizedException when staff is inactive")
    void loginStaff_UserInactive() {
        StaffLoginRequest loginRequest = new StaffLoginRequest("thuong", "1234");
        User inactiveStaff = User.builder()
                .id(sampleUserId)
                .tenantId(sampleTenantId)
                .username("thuong")
                .passwordHash("$2a$10$hashedPin1234")
                .status(UserStatus.INACTIVE)
                .build();

        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.of(activeTenant));
        when(userRepository.findByTenantIdAndUsernameIgnoreCase(sampleTenantId, "thuong")).thenReturn(Optional.of(inactiveStaff));

        assertThatThrownBy(() -> staffService.loginStaff(loginRequest))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessage("Invalid username or PIN");

        verify(passwordEncoder, never()).matches(any(), any());
    }

    @Test
    @DisplayName("US-02 [Staff Login]: Should throw UnauthorizedException when PIN does not match")
    void loginStaff_WrongPin() {
        StaffLoginRequest loginRequest = new StaffLoginRequest("thuong", "9999");
        User staff = User.builder()
                .id(sampleUserId)
                .tenantId(sampleTenantId)
                .username("thuong")
                .passwordHash("$2a$10$hashedPin1234")
                .status(UserStatus.ACTIVE)
                .build();

        when(tenantRepository.findById(sampleTenantId)).thenReturn(Optional.of(activeTenant));
        when(userRepository.findByTenantIdAndUsernameIgnoreCase(sampleTenantId, "thuong")).thenReturn(Optional.of(staff));
        when(passwordEncoder.matches("9999", "$2a$10$hashedPin1234")).thenReturn(false);

        assertThatThrownBy(() -> staffService.loginStaff(loginRequest))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessage("Invalid username or PIN");
    }
}
