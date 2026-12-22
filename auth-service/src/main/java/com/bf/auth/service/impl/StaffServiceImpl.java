package com.bf.auth.service.impl;

import com.bf.auth.repository.BranchPaymentSettingsRepository;
import com.bf.auth.service.AccessRevocationStore;
import com.bf.auth.device.OwnerActivity;
import com.bf.auth.dto.request.AssignStaffBranchRequest;
import com.bf.auth.dto.request.CreateStaffRequest;
import com.bf.auth.dto.request.StaffControl;
import com.bf.auth.dto.request.StaffLoginRequest;
import com.bf.auth.dto.response.StaffLoginResponse;
import com.bf.auth.dto.response.StaffResponse;
import com.bf.auth.dto.response.StaffUnlockResponse;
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
import com.bf.auth.service.StaffLoginAttemptService;
import com.bf.auth.service.StaffService;
import com.bf.auth.service.StaffSessionService;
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

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class StaffServiceImpl implements StaffService {

    // A temporary credential must never authorize an ordinary PIN check or a privileged action.
    // Only the login flow strips this marker, and it requires rotation before issuing a session.
    private static final String TEMPORARY = "{staff-temporary}";

    private static String loginHash(User staff) {
        String encoded = staff.getPasswordHash();
        return encoded != null && encoded.startsWith(TEMPORARY)
                ? encoded.substring(TEMPORARY.length()) : encoded;
    }

    @Override
    @Transactional(readOnly = true)
    public CurrentBranch currentBranch() {
        UUID tenant = TenantContextHolder.requireTenantId();
        UUID branch = TenantContextHolder.getBranchId();
        if (branch == null) {
            throw new AccessDeniedException("Branch required");
        }
        return branchRepository.findByIdAndTenantId(branch, tenant)
                .filter(row -> "ACTIVE".equals(row.getStatus()))
                .map(row -> {
                    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
                    if (auth == null || !auth.isAuthenticated() || auth.getAuthorities().stream()
                            .noneMatch(grant -> "ROLE_CASHIER".equals(grant.getAuthority()))) {
                        return new CurrentBranch(branch, row.getName());
                    }
                    boolean ready = paymentSettings.findByTenantIdAndBranchId(tenant, branch)
                            .filter(settings -> settings.isVietQrEnabled() && settings.getVietQrVerifiedAt() != null)
                            .isPresent();
                    return new CurrentBranch(branch, row.getName(), ready, row.getAddress(), row.getPhone());
                })
                .orElseThrow(() -> new AccessDeniedException("Branch unavailable"));
    }

    @Override
    @Transactional(readOnly = true)
    public List<StaffDisplay> branchNames() {
        UUID tenant = TenantContextHolder.requireTenantId();
        UUID branch = TenantContextHolder.getBranchId();
        if (branch == null) {
            throw new AccessDeniedException("Branch required");
        }
        return userRepository
                .findAllByTenantIdAndBranchIdAndRoleCodeInOrderByCreatedAtDesc(
                        tenant, branch, STAFF_LOGIN_ROLES)
                .stream()
                .filter(user -> tenant.equals(user.getTenantId()) && branch.equals(user.getBranchId()))
                .filter(user -> user.getFullName() != null && !user.getFullName().isBlank())
                .map(user -> new StaffDisplay(user.getId(), user.getFullName()))
                .toList();
    }

    private static final Set<String> STAFF_LOGIN_ROLES =
            Set.of("CASHIER", "WAITER", "KITCHEN", "STOREKEEPER", "MANAGER");

    private final BranchPaymentSettingsRepository paymentSettings;
    private final OwnerActivity activity;
    private final UserRepository userRepository;
    private final TenantRepository tenantRepository;
    private final RoleRepository roleRepository;
    private final UserRoleRepository userRoleRepository;
    private final BranchRepository branchRepository;
    private final PasswordEncoder passwordEncoder;
    private final StaffMapper staffMapper;
    private final JwtTokenService jwtTokenService;
    private final StaffLoginAttemptService loginAttempts;
    private final StaffSessionService sessions;
    private final AccessRevocationStore revocations;

    @Override
    @Transactional(readOnly = true)
    public List<StaffResponse> listStaffs() {
        UUID tenantId = TenantContextHolder.requireTenantId();
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean isManager =
                auth != null
                        && auth.getAuthorities().stream()
                                .anyMatch(
                                        a ->
                                                a.getAuthority().equals("ROLE_MANAGER")
                                                        || a.getAuthority().equals("MANAGER"));

        List<User> staffs;
        if (isManager) {
            UUID managerBranchId = resolveCallerBranchId(auth, tenantId);
            if (managerBranchId == null) {
                return List.of();
            }
            staffs =
                    userRepository
                            .findAllByTenantIdAndBranchIdAndRoleCodeInOrderByCreatedAtDesc(
                                    tenantId, managerBranchId, STAFF_LOGIN_ROLES);
        } else {
            staffs =
                    userRepository.findAllByTenantIdAndRoleCodeInOrderByCreatedAtDesc(
                            tenantId, STAFF_LOGIN_ROLES);
        }

        Map<String, Instant> activeLocks =
                loginAttempts != null ? loginAttempts.findActiveLocks(tenantId) : Map.of();

        return staffs.stream()
                .map(
                        staff -> {
                            StaffResponse base = staffMapper.toStaffResponse(staff);
                            String normalized =
                                    staff.getUsername() == null
                                            ? ""
                                            : staff.getUsername().toLowerCase(Locale.ROOT).trim();
                            Instant lockedUntil = activeLocks.get(normalized);
                            return lockedUntil != null ? base.applyPinLock(lockedUntil) : base;
                        })
                .toList();
    }

    @Override
    @Transactional
    public StaffResponse createStaff(CreateStaffRequest request) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        log.info(
                "Creating staff user '{}' with role '{}' for tenant '{}'",
                request.username(),
                request.role(),
                tenantId);

        // 1. Verify tenant exists and is active
        Tenant tenant =
                tenantRepository
                        .findById(tenantId)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Store not found with ID: " + tenantId));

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
        boolean isManager =
                auth != null
                        && auth.getAuthorities().stream()
                                .anyMatch(
                                        a ->
                                                a.getAuthority().equals("ROLE_MANAGER")
                                                        || a.getAuthority().equals("MANAGER"));

        UUID effectiveBranchId;
        if (isManager) {
            if (request.role() == StaffRole.MANAGER) {
                throw new AccessDeniedException(
                        "Managers are not authorized to create other manager accounts");
            }

            UUID managerBranchId = resolveCallerBranchId(auth, tenantId);
            if (managerBranchId == null) {
                throw new BadRequestException(
                        "Current manager is not assigned to any branch. Cannot create staff.");
            }
            effectiveBranchId = managerBranchId;
            log.info(
                    "Manager '{}' automatically assigned branch '{}' to new staff '{}'",
                    auth.getName(),
                    effectiveBranchId,
                    request.username());
        } else {
            // Owner / Admin role
            if (request.role() == StaffRole.MANAGER && request.branchId() == null) {
                throw new BadRequestException(
                        "Branch ID is required when creating a Manager account");
            }

            if (request.branchId() != null && branchRepository != null) {
                Branch branch =
                        branchRepository
                                .findByIdAndTenantId(request.branchId(), tenantId)
                                .orElseThrow(
                                        () ->
                                                new ResourceNotFoundException(
                                                        "Branch not found in this store: "
                                                                + request.branchId()));
                effectiveBranchId = branch.getId();
            } else {
                effectiveBranchId = null;
            }
        }

        // 4. Hash 4-digit PIN using BCrypt
        String passwordHash = passwordEncoder.encode(request.pin());

        // 5. Save User entity
        User staff =
                User.builder()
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
        Role role =
                roleRepository
                        .findByRoleCode(request.role().name())
                        .orElseGet(
                                () ->
                                        roleRepository.save(
                                                Role.builder()
                                                        .roleCode(request.role().name())
                                                        .roleName(request.role().name())
                                                        .description(
                                                                "Staff role: "
                                                                        + request.role().name())
                                                        .build()));

        if (!userRoleRepository.existsByUserIdAndRoleId(savedStaff.getId(), role.getId())) {
            userRoleRepository.save(
                    UserRole.builder()
                            .tenantId(tenantId)
                            .userId(savedStaff.getId())
                            .roleId(role.getId())
                            .build());
        }

        log.info(
                "Staff user '{}' (ID: {}) created successfully for tenant '{}' with branch '{}'",
                savedStaff.getUsername(),
                savedStaff.getId(),
                tenantId,
                effectiveBranchId);

        // 7. Map to StaffResponse DTO
        activity.staff(tenantId, savedStaff.getId(),
                OwnerActivity.Action.STAFF_CREATE, null, request.role().name());
        return staffMapper.toStaffResponse(savedStaff);
    }

    @Override
    @Transactional
    public StaffResponse assignBranch(UUID staffId, AssignStaffBranchRequest request) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        User staff =
                userRepository
                        .findById(staffId)
                        .filter(u -> tenantId.equals(u.getTenantId()))
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Staff member not found with ID: " + staffId));

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean isManager =
                auth != null
                        && auth.getAuthorities().stream()
                                .anyMatch(
                                        a ->
                                                a.getAuthority().equals("ROLE_MANAGER")
                                                        || a.getAuthority().equals("MANAGER"));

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
                Branch branch =
                        branchRepository
                                .findByIdAndTenantId(request.branchId(), tenantId)
                                .orElseThrow(
                                        () ->
                                                new ResourceNotFoundException(
                                                        "Branch not found in this store: "
                                                                + request.branchId()));
                targetBranchId = branch.getId();
            } else {
                targetBranchId = request.branchId();
            }
        }

        if (!targetBranchId.equals(staff.getBranchId())) {
            activity.staff(tenantId, staffId, OwnerActivity.Action.STAFF_BRANCH,
                    staff.getBranchId() == null ? null : staff.getBranchId().toString(), targetBranchId.toString());
        }
        staff.setBranchId(targetBranchId);
        User updatedStaff = userRepository.save(staff);
        log.info(
                "Assigned staff '{}' (ID: {}) to branch '{}'",
                updatedStaff.getUsername(),
                staffId,
                targetBranchId);

        return staffMapper.toStaffResponse(updatedStaff);
    }

    @Override
    @Transactional(noRollbackFor = UnauthorizedException.class)
    public StaffLoginResponse loginStaff(StaffLoginRequest request) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        log.info(
                "Staff login attempt for username '{}' in tenant '{}'",
                request.username(),
                tenantId);

        // 1. Verify tenant exists and is active
        Tenant tenant =
                tenantRepository
                        .findById(tenantId)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Store not found with ID: " + tenantId));

        if (tenant.getStatus() != TenantStatus.ACTIVE) {
            throw new BadRequestException(
                    "Store is not active. Cannot authenticate staff members.");
        }

        // 2. Query staff user by tenantId and normalized username
        String normalizedUsername = request.username().toLowerCase(Locale.ROOT).trim();
        if (loginAttempts.lockAndCheck(tenantId, normalizedUsername)) {
            throw new UnauthorizedException("Invalid username or PIN");
        }
        User staff = userRepository.lockStaffLogin(tenantId, normalizedUsername).orElse(null);

        // 3. Check staff status and verify 4-digit PIN hash
        if (staff == null
                || staff.getStatus() != UserStatus.ACTIVE
                || !hasStaffLoginRole(staff, request.pin())
                || !passwordEncoder.matches(request.pin(), loginHash(staff))) {
            loginAttempts.failure(tenantId, normalizedUsername);
            log.warn(
                    "Failed staff login attempt for username '{}' in tenant '{}'",
                    normalizedUsername,
                    tenantId);
            throw new UnauthorizedException("Invalid username or PIN");
        }

        // 4. Branch restriction check:
        // If staff is assigned to a specific branch, and login terminal has a specific branch
        // context, verify matching
        UUID contextBranchId = TenantContextHolder.getBranchId();
        if (staff.getBranchId() != null
                && contextBranchId != null
                && !staff.getBranchId().equals(contextBranchId)) {
            log.warn(
                    "Staff '{}' belongs to branch '{}' but attempted to log in at branch '{}'",
                    staff.getUsername(),
                    staff.getBranchId(),
                    contextBranchId);
            throw new AccessDeniedException(
                    "Access denied: You are assigned to a different branch");
        }

        log.info(
                "Staff user '{}' (ID: {}) authenticated successfully for tenant '{}'",
                staff.getUsername(),
                staff.getId(),
                tenantId);

        if (staff.getPasswordHash().startsWith(TEMPORARY) && request.newPin() == null) {
            throw new BadRequestException("Hãy chọn Đổi PIN và đặt PIN mới trước khi đăng nhập.");
        }
        if (request.newPin() != null) {
            validateNewPin(staff, request.newPin());
            staff.setPasswordHash(passwordEncoder.encode(request.newPin()));
            userRepository.saveAndFlush(staff);
            revocations.revokeUser(staff.getId());
        }
        StaffLoginResponse response = sessions.issue(staff, tenantId);
        if (request.newPin() != null) {
            sessions.recordPinChange(tenantId, staff.getId());
        }
        loginAttempts.clear(tenantId, normalizedUsername);

        return response;
    }

    private void validateNewPin(User staff, String pin) {
        boolean manager = "MANAGER".equals(staff.getRoleCode())
                || userRoleRepository.findRoleCodesByUserId(staff.getId()).contains("MANAGER");
        if (pin == null || !pin.matches(manager ? "[0-9]{6}" : "[0-9]{4}")
                || passwordEncoder.matches(pin, loginHash(staff))) {
            throw new BadRequestException("PIN mới phải khác PIN cũ, gồm 6 số cho quản lý, 4 số cho nhân viên.");
        }
    }

    @Override
    @Transactional
    public void control(UUID staffId, StaffControl input) {
        UUID tenant = TenantContextHolder.requireTenantId();
        User staff = userRepository.lockById(staffId)
                .filter(user -> tenant.equals(user.getTenantId()))
                .filter(user -> user.getRoleCode() != null && STAFF_LOGIN_ROLES.contains(user.getRoleCode()))
                .orElseThrow(() -> new ResourceNotFoundException("Staff not found"));
        if (userRoleRepository.findRoleCodesByUserId(staffId).stream()
                .anyMatch(role -> !STAFF_LOGIN_ROLES.contains(role))) {
            throw new AccessDeniedException("Staff account required");
        }
        UserStatus before = staff.getStatus();
        OwnerActivity.Action event;
        if (input.action() == StaffControl.Action.RESET_PIN && before == UserStatus.ACTIVE) {
            validateNewPin(staff, input.temporaryPin());
            staff.setPasswordHash(TEMPORARY + passwordEncoder.encode(input.temporaryPin()));
            event = OwnerActivity.Action.STAFF_RESET;
        } else if (input.action() == StaffControl.Action.LOCK && before == UserStatus.ACTIVE) {
            staff.setStatus(UserStatus.LOCKED);
            event = OwnerActivity.Action.STAFF_LOCK;
        } else if (input.action() == StaffControl.Action.RESTORE && before == UserStatus.LOCKED) {
            staff.setStatus(UserStatus.ACTIVE);
            event = OwnerActivity.Action.STAFF_RESTORE;
        } else {
            throw new BadRequestException("Trạng thái tài khoản đã thay đổi. Hãy tải lại danh sách.");
        }
        userRepository.saveAndFlush(staff);
        revocations.revokeUser(staffId);
        activity.staff(tenant, staffId, event, before.name(), staff.getStatus().name());
    }

    @Override
    @Transactional
    public StaffUnlockResponse unlockLogin(UUID staffId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        User staff =
                userRepository
                        .findById(staffId)
                        .filter(user -> tenantId.equals(user.getTenantId()))
                        .orElseThrow(() -> new ResourceNotFoundException("Staff not found"));
        Authentication caller = SecurityContextHolder.getContext().getAuthentication();
        boolean owner =
                caller != null
                        && caller.getAuthorities().stream()
                                .anyMatch(
                                        authority -> "ROLE_OWNER".equals(authority.getAuthority()));
        boolean manager =
                caller != null
                        && caller.getAuthorities().stream()
                                .anyMatch(
                                        authority ->
                                                "ROLE_MANAGER".equals(authority.getAuthority()));
        UUID callerBranch = TenantContextHolder.getBranchId();
        if (!owner
                && (!manager
                        || callerBranch == null
                        || !callerBranch.equals(staff.getBranchId()))) {
            throw new AccessDeniedException("Cannot unlock staff outside your branch");
        }
        String username = staff.getUsername().toLowerCase(Locale.ROOT).trim();
        boolean wasLocked = loginAttempts.lockAndCheck(tenantId, username);
        loginAttempts.clear(tenantId, username);
        activity.staff(tenantId, staffId, OwnerActivity.Action.STAFF_UNLOCK, null, "UNLOCKED");
        return new StaffUnlockResponse(staffId, wasLocked);
    }

    private boolean hasStaffLoginRole(User staff, String pin) {
        if (staff.getRoleCode() == null || !STAFF_LOGIN_ROLES.contains(staff.getRoleCode())) {
            return false;
        }
        List<String> roles = userRoleRepository.findRoleCodesByUserId(staff.getId());
        for (String role : roles) {
            if (!STAFF_LOGIN_ROLES.contains(role)) {
                return false;
            }
        }
        // Match the role source used by JWT issuance, including a MANAGER membership.
        boolean manager = "MANAGER".equals(staff.getRoleCode()) || roles.contains("MANAGER");
        return !manager || pin.length() == 6;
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
            return userRepository.findById(userId).map(User::getBranchId).orElse(null);
        } catch (IllegalArgumentException ignored) {
            return userRepository
                    .findByTenantIdAndUsernameIgnoreCase(tenantId, auth.getName())
                    .map(User::getBranchId)
                    .orElse(null);
        }
    }
}
