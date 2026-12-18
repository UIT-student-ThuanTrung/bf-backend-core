package com.bf.auth.service.impl;

import com.bf.auth.service.AuthSqlScope;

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
import com.bf.auth.service.TenantRegistrationService;
import com.bf.auth.service.AuthIdentityTransactions;
import com.bf.auth.service.IdentityChallengeStore;
import com.bf.auth.service.IdentityProofs;
import com.bf.auth.exception.IdentityOperationException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.bf.common.exception.DuplicateResourceException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.Locale;

@Service
@RequiredArgsConstructor
@Slf4j
public class TenantRegistrationServiceImpl implements TenantRegistrationService {

    private final AuthSqlScope sqlScope;
    private final UserRepository userRepository;
    private final TenantRepository tenantRepository;
    private final RoleRepository roleRepository;
    private final UserRoleRepository userRoleRepository;
    private final BranchRepository branchRepository;
    private final PasswordEncoder passwordEncoder;
    private final TenantRegistrationMapper tenantRegistrationMapper;
    private final AuthIdentityTransactions transactions;
    private final IdentityChallengeStore challenges;
    private final IdentityProofs proofs;
    private final ObjectMapper receipts = new ObjectMapper().findAndRegisterModules();

    @Override
    public RegisterAccountResponse registerAccount(RegisterAccountRequest request) {
        return transactions.required(() -> TenantContextHolder.executeAsSystem(() -> registerPendingAccount(request)));
    }

    private RegisterAccountResponse registerPendingAccount(RegisterAccountRequest request) {
        log.info("Processing step 1: Registering owner account with email: {}", request.email());

        sqlScope.registration(request.email().toLowerCase(Locale.ROOT).trim(), request.phone().trim());
        if (userRepository.existsByEmail(request.email())) {
            throw new DuplicateResourceException("Email '" + request.email() + "' is already registered");
        }

        if (userRepository.existsByPhone(request.phone())) {
            throw new DuplicateResourceException("Phone number '" + request.phone() + "' is already registered");
        }

        User user = User.builder()
                .username(request.email().toLowerCase(Locale.ROOT).trim())
                .email(request.email().toLowerCase(Locale.ROOT).trim())
                .phone(request.phone().trim())
                .fullName(request.fullName().trim())
                .status(UserStatus.PENDING_STORE)
                .build();

        User savedUser = userRepository.saveAndFlush(user);
        log.info("Registered owner account with ID: {}", savedUser.getId());

        String proof = proofs.issue();
        long revision = challenges.lockState(savedUser.getId());
        Instant deadline = challenges.now().plus(Duration.ofMinutes(30));
        challenges.issue(proofs.hash(proof), savedUser.getId(), "FIRST_STORE", revision, deadline);
        return new RegisterAccountResponse(savedUser.getId(), savedUser.getFullName(), savedUser.getPhone(),
                savedUser.getEmail(), savedUser.getStatus(), savedUser.getCreatedAt(), proof, deadline);
    }

    @Override
    public CreateStoreResponse createStore(CreateStoreRequest request, String proof) {
        String hash = proofs.hash(proof);
        String fingerprint = proofs.fingerprint(proof, request);
        return transactions.required(() -> TenantContextHolder.executeAsSystem(() -> {
            var candidate = challenges.find(hash, false);
            if (!candidate.userId().equals(request.userId())) {
                throw new IdentityOperationException(401, "INVALID_IDENTITY_PROOF");
            }
            sqlScope.subject(candidate.userId());
            User user = userRepository.lockById(candidate.userId())
                    .orElseThrow(() -> new IdentityOperationException(401, "INVALID_IDENTITY_PROOF"));
            long revision = challenges.lockState(user.getId());
            var challenge = challenges.find(hash, true);
            if (!"FIRST_STORE".equals(challenge.purpose())) {
                throw new IdentityOperationException(403, "IDENTITY_PURPOSE_MISMATCH");
            }
            if (!challenge.expiresAt().isAfter(challenges.now())) {
                throw new IdentityOperationException(401, "INVALID_IDENTITY_PROOF");
            }
            if (challenge.revision() != revision) {
                throw new IdentityOperationException(409, "IDENTITY_STATE_CHANGED");
            }
            if (challenge.consumedAt() != null) {
                if (!proofs.same(fingerprint, challenge.operationMac())) {
                    throw new IdentityOperationException(409, "REGISTRATION_REPLAY_CONFLICT");
                }
                try {
                    return receipts.readValue(challenge.receipt(), CreateStoreResponse.class);
                } catch (JsonProcessingException invalidReceipt) {
                    throw new IdentityOperationException(503, "IDENTITY_RECEIPT_UNAVAILABLE");
                }
            }
            if (user.getStatus() != UserStatus.PENDING_STORE || user.getTenantId() != null
                    || user.getPasswordHash() != null || user.getRoleCode() != null
                    || !userRoleRepository.findByUserId(user.getId()).isEmpty()) {
                throw new IdentityOperationException(409, "REGISTRATION_LIFECYCLE_CONFLICT");
            }
            CreateStoreResponse response = completeFirstStore(request, user);
            userRepository.flush();
            try {
                challenges.completeRegistration(hash, challenges.lockState(user.getId()), fingerprint,
                        receipts.writeValueAsString(response));
            } catch (JsonProcessingException invalidReceipt) {
                throw new IdentityOperationException(503, "IDENTITY_RECEIPT_UNAVAILABLE");
            }
            return response;
        }));
    }

    private CreateStoreResponse completeFirstStore(CreateStoreRequest request, User user) {
        if (Set.of("admin", "api", "www", "app").contains(request.tenantCode())) {
            throw new IdentityOperationException(409, "TENANT_CODE_RESERVED");
        }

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

        sqlScope.firstStore(savedTenant.getId());
        // 2. Create default branch for the tenant (US-01 / v5 Architecture)
        {
            Branch defaultBranch = Branch.builder()
                    .tenantId(savedTenant.getId())
                    .branchCode("CN-DEFAULT")
                    .name(savedTenant.getTenantName() + " - Chi nhánh chính")
                    .isDefault(true)
                    .status("ACTIVE")
                    .build();
            branchRepository.save(defaultBranch);
        }

        // 3. Activate user, set primary tenantId if first store, and hash password
        user.setTenantId(savedTenant.getId());
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setRoleCode("OWNER");
        user.setStatus(UserStatus.ACTIVE);
        User updatedUser = userRepository.save(user);

        // 4. Assign OWNER role with tenant_id in user_roles
        Role ownerRole = roleRepository.findByRoleCode("OWNER")
                .orElseGet(() -> roleRepository.save(Role.builder()
                        .roleCode("OWNER")
                        .roleName("Store Owner")
                        .description("Store administrator with full privileges")
                        .build()));

        userRoleRepository.saveAndFlush(UserRole.builder()
                    .tenantId(savedTenant.getId())
                    .userId(updatedUser.getId())
                    .roleId(ownerRole.getId())
                    .build());

        return tenantRegistrationMapper.toCreateStoreResponse(savedTenant, updatedUser);
    }
}
