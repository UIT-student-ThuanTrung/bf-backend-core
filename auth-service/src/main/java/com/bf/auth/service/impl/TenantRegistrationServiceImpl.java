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
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.auth.mapper.TenantRegistrationMapper;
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
    private final TenantRegistrationMapper tenantRegistrationMapper;

    @Override
    @Transactional
    public RegisterAccountResponse registerAccount(RegisterAccountRequest request) {
        log.info("Processing step 1: Registering owner account with email: {}", request.email());

        String normalizedEmail = request.email().toLowerCase().trim();
        String normalizedPhone = request.phone().trim();

        if (userRepository.existsByEmail(normalizedEmail)) {
            throw new DuplicateResourceException("Email '" + request.email() + "' is already registered");
        }

        if (userRepository.existsByPhone(normalizedPhone)) {
            throw new DuplicateResourceException("Phone number '" + request.phone() + "' is already registered");
        }

        User user = User.builder()
                .username(normalizedEmail)
                .email(normalizedEmail)
                .phone(normalizedPhone)
                .fullName(request.fullName().trim())
                .status(UserStatus.PENDING_STORE)
                .build();

        User savedUser = userRepository.save(user);

        return tenantRegistrationMapper.toRegisterAccountResponse(savedUser);
    }

    @Override
    @Transactional
    public CreateStoreResponse createStore(CreateStoreRequest request) {
        log.info("Processing step 2: Creating store '{}' (code: {}) for user ID: {}",
                request.storeName(), request.tenantCode(), request.userId());

        User user = userRepository.findById(request.userId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found with ID: " + request.userId()));

        if (tenantRepository.existsByTenantCode(request.tenantCode())) {
            throw new DuplicateResourceException("Tenant code '" + request.tenantCode() + "' is already in use");
        }

        // 1. Create and save Tenant linked to owner
        Tenant tenant = Tenant.builder()
                .tenantCode(request.tenantCode().toLowerCase().trim())
                .tenantName(request.storeName().trim())
                .ownerId(user.getId())
                .status(TenantStatus.ACTIVE)
                .build();
        Tenant savedTenant = tenantRepository.save(tenant);

        // 2. Activate user, set primary tenantId if first store, and hash password
        if (user.getTenantId() == null) {
            user.setTenantId(savedTenant.getId());
        }
        if (user.getPasswordHash() == null) {
            user.setPasswordHash(passwordEncoder.encode(request.password()));
        }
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

        return tenantRegistrationMapper.toCreateStoreResponse(savedTenant, updatedUser);
    }
}
