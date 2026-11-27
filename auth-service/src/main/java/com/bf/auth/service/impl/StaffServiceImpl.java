package com.bf.auth.service.impl;

import com.bf.auth.dto.request.AssignStaffBranchRequest;
import com.bf.auth.dto.request.CreateStaffRequest;
import com.bf.auth.dto.request.StaffLoginRequest;
import com.bf.auth.dto.response.StaffLoginResponse;
import com.bf.auth.dto.response.StaffResponse;
import com.bf.auth.entity.Branch;
import com.bf.auth.entity.Role;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.UserRole;
import com.bf.auth.entity.enums.StaffRole;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.mapper.StaffMapper;
import com.bf.auth.repository.BranchRepository;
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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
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
    private final BranchRepository branchRepository;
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

        // 3. Determine caller role and resolve target branch
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean isManager = auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_MANAGER") || a.getAuthority().equals("MANAGER"));

        UUID effectiveBranchId;
        if (isManager) {
            if (request.role() == StaffRole.MANAGER) {
                throw new AccessDeniedException("Managers are not authorized to create other manager accounts");
            }

            UUID managerBranchId = resolveCallerBranchId(auth, tenantId);
            if (managerBranchId == null) {
                throw new BadRequestException("Current manager is not assigned to any branch. Cannot create staff.");
            }
            effectiveBranchId = managerBranchId;
            log.info("Manager '{}' automatically assigned branch '{}' to new staff '{}'",
                    auth.getName(), effectiveBranchId, request.username());
        } else {
            // Owner / Admin role
            if (request.role() == StaffRole.MANAGER && request.branchId() == null) {
                throw new BadRequestException("Branch ID is required when creating a Manager account");
            }

            if (request.branchId() != null && branchRepository != null) {
                Branch branch = branchRepository.findByIdAndTenantId(request.branchId(), tenantId)
                        .orElseThrow(() -> new ResourceNotFoundException("Branch not found in this store: " + request.branchId()));
                effectiveBranchId = branch.getId();
            } else {
                effectiveBranchId = null;
            }
        }

        // 4. Hash 4-digit PIN using BCrypt
        String passwordHash = passwordEncoder.encode(request.pin());

        // 5. Save User entity
        User staff = User.builder()
                .tenantId(tenantId)
                .branchId(effectiveBranchId)
                .username(normalizedUsername)
                .passwordHash(passwordHash)
                .fullName(request.fullName().trim())
                .roleCode(request.role().name())
                .status(UserStatus.ACTIVE)
                .build();

        User savedStaff = userRepository.save(staff);

        // 6. Assign role in user_roles table with tenant_id (v5 architecture)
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

        log.info("Staff user '{}' (ID: {}) created successfully for tenant '{}' with branch '{}'",
                savedStaff.getUsername(), savedStaff.getId(), tenantId, effectiveBranchId);

        // 7. Map to StaffResponse DTO
        return staffMapper.toStaffResponse(savedStaff);
    }

    @Override
    @Transactional
    public StaffResponse assignBranch(UUID staffId, AssignStaffBranchRequest request) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        User staff = userRepository.findById(staffId)
                .filter(u -> tenantId.equals(u.getTenantId()))
                .orElseThrow(() -> new ResourceNotFoundException("Staff member not found with ID: " + staffId));

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean isManager = auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_MANAGER") || a.getAuthority().equals("MANAGER"));

        UUID targetBranchId;
        if (isManager) {
            UUID managerBranchId = resolveCallerBranchId(auth, tenantId);
            if (managerBranchId == null) {
                throw new BadRequestException("Current manager is not assigned to any branch.");
            }
            targetBranchId = managerBranchId;
        } else {
            if (request == null || request.branchId() == null) {
                throw new BadRequestException("Branch ID is required for branch assignment");
            }
            if (branchRepository != null) {
                Branch branch = branchRepository.findByIdAndTenantId(request.branchId(), tenantId)
                        .orElseThrow(() -> new ResourceNotFoundException("Branch not found in this store: " + request.branchId()));
                targetBranchId = branch.getId();
            } else {
                targetBranchId = request.branchId();
            }
        }

        staff.setBranchId(targetBranchId);
        User updatedStaff = userRepository.save(staff);
        log.info("Assigned staff '{}' (ID: {}) to branch '{}'", updatedStaff.getUsername(), staffId, targetBranchId);

        return staffMapper.toStaffResponse(updatedStaff);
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

        // 4. Branch restriction check:
        // If staff is assigned to a specific branch, and login terminal has a specific branch context, verify matching
        UUID contextBranchId = TenantContextHolder.getBranchId();
        if (staff.getBranchId() != null && contextBranchId != null && !staff.getBranchId().equals(contextBranchId)) {
            log.warn("Staff '{}' belongs to branch '{}' but attempted to log in at branch '{}'",
                    staff.getUsername(), staff.getBranchId(), contextBranchId);
            throw new AccessDeniedException("Access denied: You are assigned to a different branch");
        }

        log.info("Staff user '{}' (ID: {}) authenticated successfully for tenant '{}'",
                staff.getUsername(), staff.getId(), tenantId);

        String token = jwtTokenService.generateStaffToken(staff, tenantId);
        long expiresIn = jwtTokenService.getExpirationSeconds();

        return staffMapper.toStaffLoginResponse(staff, token, "Bearer", expiresIn);
    }

    private UUID resolveCallerBranchId(Authentication auth, UUID tenantId) {
        UUID branchId = TenantContextHolder.getBranchId();
        if (branchId != null) {
            return branchId;
        }

        if (auth == null || auth.getName() == null) {
            return null;
        }

        try {
            UUID userId = UUID.fromString(auth.getName());
            return userRepository.findById(userId)
                    .map(User::getBranchId)
                    .orElse(null);
        } catch (IllegalArgumentException ignored) {
            return userRepository.findByTenantIdAndUsernameIgnoreCase(tenantId, auth.getName())
                    .map(User::getBranchId)
                    .orElse(null);
        }
    }
}
