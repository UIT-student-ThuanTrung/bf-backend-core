package com.bf.auth.service.impl;

import com.bf.auth.dto.request.CreateStoreRequest;
import com.bf.auth.dto.request.RegisterAccountRequest;
import com.bf.auth.dto.response.CreateStoreResponse;
import com.bf.auth.dto.response.RegisterAccountResponse;
import com.bf.auth.entity.Role;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.UserRole;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.exception.DuplicateResourceException;
import com.bf.auth.exception.ResourceNotFoundException;
import com.bf.auth.repository.RoleRepository;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.repository.UserRoleRepository;
import com.bf.auth.service.TenantRegistrationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class TenantRegistrationServiceImpl implements TenantRegistrationService {

    private final UserRepository userRepository;
    private final TenantRepository tenantRepository;
    private final RoleRepository roleRepository;
    private final UserRoleRepository userRoleRepository;
    private final PasswordEncoder passwordEncoder;

    @Override
    @Transactional
    public RegisterAccountResponse registerAccount(RegisterAccountRequest request) {
        log.info("Processing step 1: Registering owner account with email: {}", request.getEmail());

        if (userRepository.existsByEmail(request.getEmail())) {
            throw new DuplicateResourceException("Email '" + request.getEmail() + "' is already registered");
        }

        if (userRepository.existsByPhone(request.getPhone())) {
            throw new DuplicateResourceException("Phone number '" + request.getPhone() + "' is already registered");
        }

        User user = User.builder()
                .username(request.getEmail())
                .email(request.getEmail())
                .phone(request.getPhone())
                .fullName(request.getFullName())
                .status(UserStatus.PENDING_STORE)
                .build();

        User savedUser = userRepository.save(user);

        return RegisterAccountResponse.builder()
                .userId(savedUser.getId())
                .fullName(savedUser.getFullName())
                .phone(savedUser.getPhone())
                .email(savedUser.getEmail())
                .status(savedUser.getStatus())
                .createdAt(savedUser.getCreatedAt())
                .message("Owner account registered successfully. Please proceed to create your store.")
                .build();
    }

    @Override
    @Transactional
    public CreateStoreResponse createStore(CreateStoreRequest request) {
        log.info("Processing step 2: Creating store '{}' (code: {}) for user ID: {}",
                request.getStoreName(), request.getTenantCode(), request.getUserId());

        User user = userRepository.findById(request.getUserId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found with ID: " + request.getUserId()));

        if (tenantRepository.existsByTenantCode(request.getTenantCode())) {
            throw new DuplicateResourceException("Tenant code '" + request.getTenantCode() + "' is already in use");
        }

        // 1. Create and save Tenant
        Tenant tenant = Tenant.builder()
                .tenantCode(request.getTenantCode().toLowerCase().trim())
                .tenantName(request.getStoreName().trim())
                .status(TenantStatus.ACTIVE)
                .build();
        Tenant savedTenant = tenantRepository.save(tenant);

        // 2. Update User with tenantId, password, roleCode, and status
        user.setTenantId(savedTenant.getId());
        user.setPasswordHash(passwordEncoder.encode(request.getPassword()));
        user.setRoleCode("OWNER");
        user.setStatus(UserStatus.ACTIVE);
        User updatedUser = userRepository.save(user);

        // 3. Assign OWNER role
        Role ownerRole = roleRepository.findByRoleCode("OWNER")
                .orElseGet(() -> roleRepository.save(Role.builder()
                        .roleCode("OWNER")
                        .roleName("Store Owner")
                        .description("Store administrator with full privileges")
                        .build()));

        if (!userRoleRepository.existsByUserIdAndRoleId(updatedUser.getId(), ownerRole.getId())) {
            userRoleRepository.save(UserRole.builder()
                    .userId(updatedUser.getId())
                    .roleId(ownerRole.getId())
                    .build());
        }

        return CreateStoreResponse.builder()
                .tenantId(savedTenant.getId())
                .tenantCode(savedTenant.getTenantCode())
                .storeName(savedTenant.getTenantName())
                .tenantStatus(savedTenant.getStatus())
                .ownerId(updatedUser.getId())
                .username(updatedUser.getUsername())
                .email(updatedUser.getEmail())
                .fullName(updatedUser.getFullName())
                .roleCode(updatedUser.getRoleCode())
                .userStatus(updatedUser.getStatus())
                .createdAt(savedTenant.getCreatedAt())
                .message("Store created successfully. You can now log in and manage your business.")
                .build();
    }
}
