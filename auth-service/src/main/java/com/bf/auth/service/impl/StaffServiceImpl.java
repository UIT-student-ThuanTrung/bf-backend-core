package com.bf.auth.service.impl;

import com.bf.auth.dto.request.CreateStaffRequest;
import com.bf.auth.dto.request.StaffLoginRequest;
import com.bf.auth.dto.response.StaffLoginResponse;
import com.bf.auth.dto.response.StaffResponse;
import com.bf.auth.entity.Role;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.UserRole;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.mapper.StaffMapper;
import com.bf.auth.repository.RoleRepository;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.repository.UserRoleRepository;
import com.bf.auth.service.JwtTokenService;
import com.bf.auth.service.StaffService;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.exception.UnauthorizedException;
import com.bf.common.multitenancy.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class StaffServiceImpl implements StaffService {

    private final UserRepository userRepository;
    private final TenantRepository tenantRepository;
    private final RoleRepository roleRepository;
    private final UserRoleRepository userRoleRepository;
    private final PasswordEncoder passwordEncoder;
    private final StaffMapper staffMapper;
    private final JwtTokenService jwtTokenService;

    @Override
    @Transactional
    public StaffResponse createStaff(CreateStaffRequest request) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        log.info("Creating staff user '{}' with role '{}' for tenant '{}'",
                request.username(), request.role(), tenantId);

        // 1. Verify tenant exists and is active
        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Store not found with ID: " + tenantId));

        if (tenant.getStatus() != TenantStatus.ACTIVE) {
            throw new BadRequestException("Store is not active. Cannot add staff members.");
        }

        // 2. Check for duplicate username within the store (case-insensitive)
        String normalizedUsername = request.username().toLowerCase().trim();
        if (userRepository.existsByTenantIdAndUsernameIgnoreCase(tenantId, normalizedUsername)) {
            throw new DuplicateResourceException(
                    "Username '" + request.username() + "' is already in use in this store");
        }

        // 3. Hash 4-digit PIN using BCrypt
        String passwordHash = passwordEncoder.encode(request.pin());

        // 4. Save User entity
        User staff = User.builder()
                .tenantId(tenantId)
                .username(normalizedUsername)
                .passwordHash(passwordHash)
                .fullName(request.fullName().trim())
                .roleCode(request.role().name())
                .status(UserStatus.ACTIVE)
                .build();

        User savedStaff = userRepository.save(staff);

        // 5. Assign role in user_roles table with tenant_id (v5 architecture)
        Role role = roleRepository.findByRoleCode(request.role().name())
                .orElseGet(() -> roleRepository.save(Role.builder()
                        .roleCode(request.role().name())
                        .roleName(request.role().name())
                        .description("Staff role: " + request.role().name())
                        .build()));

        if (!userRoleRepository.existsByUserIdAndRoleId(savedStaff.getId(), role.getId())) {
            userRoleRepository.save(UserRole.builder()
                    .tenantId(tenantId)
                    .userId(savedStaff.getId())
                    .roleId(role.getId())
                    .build());
        }

        log.info("Staff user '{}' (ID: {}) created successfully for tenant '{}'",
                savedStaff.getUsername(), savedStaff.getId(), tenantId);

        // 6. Map to StaffResponse DTO
        return staffMapper.toStaffResponse(savedStaff);
    }

    @Override
    @Transactional(readOnly = true)
    public StaffLoginResponse loginStaff(StaffLoginRequest request) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        log.info("Staff login attempt for username '{}' in tenant '{}'", request.username(), tenantId);

        // 1. Verify tenant exists and is active
        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Store not found with ID: " + tenantId));

        if (tenant.getStatus() != TenantStatus.ACTIVE) {
            throw new BadRequestException("Store is not active. Cannot authenticate staff members.");
        }

        // 2. Query staff user by tenantId and normalized username
        String normalizedUsername = request.username().toLowerCase().trim();
        User staff = userRepository.findByTenantIdAndUsernameIgnoreCase(tenantId, normalizedUsername)
                .orElseThrow(() -> new UnauthorizedException("Invalid username or PIN"));

        // 3. Check staff status and verify 4-digit PIN hash
        if (staff.getStatus() != UserStatus.ACTIVE || !passwordEncoder.matches(request.pin(), staff.getPasswordHash())) {
            log.warn("Failed staff login attempt for username '{}' in tenant '{}'", normalizedUsername, tenantId);
            throw new UnauthorizedException("Invalid username or PIN");
        }

        log.info("Staff user '{}' (ID: {}) authenticated successfully for tenant '{}'",
                staff.getUsername(), staff.getId(), tenantId);

        String token = jwtTokenService.generateStaffToken(staff, tenantId);
        long expiresIn = jwtTokenService.getExpirationSeconds();

        return staffMapper.toStaffLoginResponse(staff, token, "Bearer", expiresIn);
    }
}
