package com.bf.auth.service;

import com.bf.auth.config.BranchPlanLimits;
import com.bf.auth.dto.request.CreateBranchRequest;
import com.bf.auth.dto.response.BranchContextList;
import com.bf.auth.dto.response.BranchContextSelection;
import com.bf.auth.dto.response.BranchContextSummary;
import com.bf.auth.entity.Branch;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.repository.BranchRepository;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.common.multitenancy.TenantContextHolder;
import com.nimbusds.jwt.SignedJWT;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Service
@Slf4j
@RequiredArgsConstructor
public class BranchContextService {
    private static final Set<String> ROLES = Set.of("OWNER", "MANAGER", "STOREKEEPER");
    private final UserRepository users;
    private final TenantRepository tenants;
    private final BranchRepository branches;
    private final AccessVerificationService verification;
    private final AccessRevocationStore accessStore;
    private final JwtTokenService tokens;
    private final BranchPlanLimits planLimits;

    @Transactional(readOnly = true)
    public BranchContextList list(String authorization) {
        Actor actor = actor(authorization, "GET", "/api/v1/auth/branches");
        List<BranchContextSummary> eligible =
                branches.findByTenantId(actor.tenant().getId()).stream()
                        .filter(b -> eligible(actor, b))
                        .sorted(
                                Comparator.comparing(Branch::getBranchCode)
                                        .thenComparing(Branch::getId))
                        .map(BranchContextService::summary)
                        .toList();
        UUID current =
                eligible.stream()
                        .map(BranchContextSummary::branchId)
                        .filter(id -> id.equals(actor.current()))
                        .findFirst()
                        .orElse(null);
        if (!actor.owner()
                && actor.user().getBranchId() != null
                && actor.current() != null
                && current == null) {
            throw rejected(401, "BRANCH_CONTEXT_STALE");
        }
        return new BranchContextList(
                actor.tenant().getId(), current, eligible, actor.owner() && !eligible.isEmpty());
    }

    @Transactional
    public BranchContextSummary create(String authorization, CreateBranchRequest request) {
        Actor actor = actor(authorization, "POST", "/api/v1/auth/branches");
        if (!actor.owner()) {
            throw rejected(403, "BRANCH_CREATE_FORBIDDEN");
        }
        UUID tenantId = actor.tenant().getId();
        String requestedCode = optionalText(request.branchCode());
        return TenantContextHolder.executeForTenant(tenantId, () -> {
            // The tenant lock acquired by actor serializes code allocation for this tenant.
            String code;
            if (requestedCode != null) {
                code = requestedCode.toUpperCase(Locale.ROOT);
                if (branches.existsByTenantIdAndBranchCodeIgnoreCase(tenantId, code)) {
                    throw rejected(409, "BRANCH_CODE_ALREADY_EXISTS");
                }
            } else {
                code = allocateBranchCode(tenantId);
            }
            if (planLimits.enabled()
                    && branches.countByTenantIdAndStatus(tenantId, "ACTIVE")
                            >= planLimits.limit(actor.tenant().getSubscriptionPlan())) {
                throw rejected(409, "BRANCH_PLAN_LIMIT_REACHED");
            }
            Branch branch = branches.save(Branch.builder()
                    .tenantId(tenantId)
                    .branchCode(code)
                    .name(request.name().strip())
                    .address(optionalText(request.address()))
                    .phone(optionalText(request.phone()))
                    .build());
            log.info("Branch created: actor={}, tenant={}, branch={}", actor.user().getId(), tenantId, branch.getId());
            return summary(branch);
        });
    }

    private String allocateBranchCode(UUID tenantId) {
        int sequence = branches.findByTenantId(tenantId).size() + 1;
        String candidate = String.format("CN-%03d", sequence);
        while (branches.existsByTenantIdAndBranchCodeIgnoreCase(tenantId, candidate)) {
            sequence++;
            candidate = String.format("CN-%03d", sequence);
        }
        return candidate;
    }

    @Transactional
    public BranchContextSelection select(String authorization, UUID branchId) {
        Actor actor = actor(authorization, "POST", "/api/v1/auth/switch-branch");
        if (!actor.owner()) {
            throw rejected(403, "BRANCH_SWITCH_FORBIDDEN");
        }
        if (branchId == null) {
            throw rejected(400, "BRANCH_REQUIRED");
        }
        Branch target =
                branches.findForUpdateByIdAndTenantId(branchId, actor.tenant().getId())
                        .filter(b -> eligible(actor, b))
                        .orElseThrow(() -> rejected(404, "BRANCH_NOT_AVAILABLE"));
        String token =
                tokens.generateOwnerBranchToken(
                        actor.user(), actor.tenant().getId(), target.getId());
        // Recheck the incoming credential after issuance: a revoke/deactivation must not be
        // bypassed by exchanging an old credential for the newly current security revision.
        verification.verify(actor.token(), "POST", "/api/v1/auth/switch-branch", "AUTH");
        log.info(
                "Branch context selected: actor={}, tenant={}, fromBranch={}, toBranch={}, at={}",
                actor.user().getId(),
                actor.tenant().getId(),
                actor.current(),
                target.getId(),
                accessStore.now());
        return new BranchContextSelection(
                token, "Bearer", StaffSessionService.ACCESS_SECONDS, summary(target));
    }

    private Actor actor(String authorization, String method, String path) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw rejected(401, "BRANCH_IDENTITY_INVALID");
        }
        String token = authorization.substring(7).trim();
        verification.verify(token, method, path, "AUTH");
        final UUID userId, tenantId, current;
        final String role;
        try {
            var claims = SignedJWT.parse(token).getJWTClaimsSet();
            if (!"STAFF".equals(claims.getStringClaim("access_profile"))
                    || Boolean.TRUE.equals(claims.getBooleanClaim("is_platform_admin"))
                    || Boolean.TRUE.equals(claims.getBooleanClaim("is_support_access"))) {
                throw rejected(403, "BRANCH_PROFILE_FORBIDDEN");
            }
            role = claims.getStringClaim("role");
            if (!ROLES.contains(role)) {
                throw rejected(403, "BRANCH_ROLE_FORBIDDEN");
            }
            userId = UUID.fromString(claims.getSubject());
            tenantId = UUID.fromString(claims.getStringClaim("tenant_id"));
            String branch = claims.getStringClaim("branch_id");
            current = branch == null ? null : UUID.fromString(branch);
        } catch (IdentityOperationException e) {
            throw e;
        } catch (Exception e) {
            throw rejected(401, "BRANCH_IDENTITY_INVALID");
        }
        accessStore.subject(userId);
        accessStore.tenantScope(tenantId);
        User user =
                TenantContextHolder.executeAsSystem(() -> users.findById(userId))
                        .orElseThrow(() -> rejected(401, "BRANCH_IDENTITY_INVALID"));
        Tenant tenant =
                TenantContextHolder.executeAsSystem(
                                () ->
                                        "POST".equals(method)
                                                ? tenants.findLockedById(tenantId)
                                                : tenants.findById(tenantId))
                        .orElseThrow(() -> rejected(403, "BRANCH_TENANT_FORBIDDEN"));
        if (user.getStatus() != UserStatus.ACTIVE || tenant.getStatus() != TenantStatus.ACTIVE) {
            throw rejected(403, "BRANCH_IDENTITY_INACTIVE");
        }
        if (!role.equals(user.getRoleCode())) {
            throw rejected(401, "BRANCH_ROLE_STALE");
        }
        boolean owner = "OWNER".equals(role);
        if (owner ? !userId.equals(tenant.getOwnerId()) : !tenantId.equals(user.getTenantId())) {
            throw rejected(403, "BRANCH_TENANT_FORBIDDEN");
        }
        return new Actor(user, tenant, current, owner, token);
    }

    private static boolean eligible(Actor actor, Branch branch) {
        return actor.tenant().getId().equals(branch.getTenantId())
                && "ACTIVE".equals(branch.getStatus())
                && (actor.owner() || branch.getId().equals(actor.user().getBranchId()));
    }

    private static BranchContextSummary summary(Branch b) {
        return new BranchContextSummary(b.getId(), b.getBranchCode(), b.getName(), b.getTimezone());
    }

    private static String optionalText(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static IdentityOperationException rejected(int status, String reason) {
        return new IdentityOperationException(status, reason);
    }

    private record Actor(User user, Tenant tenant, UUID current, boolean owner, String token) {}
}
