package com.bf.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bf.auth.config.BranchPlanLimits;
import com.bf.auth.dto.request.CreateBranchRequest;
import com.bf.auth.entity.Branch;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.exception.RevocationOperationException;
import com.bf.auth.repository.BranchRepository;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.UserRepository;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.util.Base64URL;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;
import java.util.UUID;

/**
 * Policy unit tests: the verifier is doubled here; actual signature/admission is covered by
 * provider tests.
 */
class BranchContextServiceTest {
    private final UserRepository users = mock(UserRepository.class);
    private final TenantRepository tenants = mock(TenantRepository.class);
    private final BranchRepository branches = mock(BranchRepository.class);
    private final AccessVerificationService verification = mock(AccessVerificationService.class);
    private final JwtTokenService tokens = mock(JwtTokenService.class);
    private final BranchContextService service =
            new BranchContextService(
                    users,
                    tenants,
                    branches,
                    verification,
                    mock(AccessRevocationStore.class),
                    tokens,
                    new BranchPlanLimits(true, 2, 3, 10, 50));

    private static String credential(UUID user, UUID tenant, String profile, String flag)
            throws Exception {
        var claims =
                new JWTClaimsSet.Builder()
                        .subject(user.toString())
                        .claim("tenant_id", tenant.toString())
                        .claim("role", "OWNER")
                        .claim("access_profile", profile);
        if (flag != null) {
            claims.claim(flag, true);
        }
        // Deliberately not a valid signature: only the policy after authoritative admission is
        // under test.
        return "Bearer "
                + new SignedJWT(
                                Base64URL.encode(new JWSHeader(JWSAlgorithm.RS256).toString()),
                                Base64URL.encode(claims.build().toString()),
                                Base64URL.encode("unit-policy-only"))
                        .serialize();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "SUPPORT", "OTHER"})
    void nonTenantProfileCannotUseOwnerRoleToList(String profile) {
        assertThatThrownBy(
                        () ->
                                service.list(
                                        credential(
                                                UUID.randomUUID(),
                                                UUID.randomUUID(),
                                                profile,
                                                null)))
                .isInstanceOf(IdentityOperationException.class)
                .satisfies(
                        e -> assertThat(((IdentityOperationException) e).status()).isEqualTo(403));
        verifyNoInteractions(users, tenants, branches, tokens);
    }

    @ParameterizedTest
    @ValueSource(strings = {"is_platform_admin", "is_support_access"})
    void tenantProfileCannotCarryPlatformOrSupportAuthority(String flag) {
        assertThatThrownBy(
                        () ->
                                service.list(
                                        credential(
                                                UUID.randomUUID(),
                                                UUID.randomUUID(),
                                                "STAFF",
                                                flag)))
                .isInstanceOf(IdentityOperationException.class);
        verifyNoInteractions(users, tenants, branches, tokens);
    }

    @Test
    void createsAnActiveNonDefaultBranchInTheOwnedTenant() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID branchId = UUID.randomUUID();
        when(users.findById(userId)).thenReturn(Optional.of(User.builder()
                .id(userId).tenantId(tenantId).roleCode("OWNER").status(UserStatus.ACTIVE).build()));
        when(tenants.findLockedById(tenantId))
                .thenReturn(Optional.of(Tenant.builder().id(tenantId).ownerId(userId).build()));
        when(branches.save(any(Branch.class))).thenAnswer(invocation -> {
            Branch branch = invocation.getArgument(0);
            assertThat(branch.getTenantId()).isEqualTo(tenantId);
            assertThat(branch.isDefault()).isFalse();
            assertThat(branch.getStatus()).isEqualTo("ACTIVE");
            assertThat(branch.getAddress()).isEqualTo("Quận 3");
            assertThat(branch.getPhone()).isNull();
            branch.setId(branchId);
            return branch;
        });
        var request = new CreateBranchRequest("cn-02", "  Chi nhánh 02 ", "Quận 3", "");
        var result = service.create(credential(userId, tenantId, "STAFF", null), request);

        assertThat(result.branchId()).isEqualTo(branchId);
        assertThat(result.branchCode()).isEqualTo("CN-02");
        assertThat(result.name()).isEqualTo("Chi nhánh 02");

        when(branches.countByTenantIdAndStatus(tenantId, "ACTIVE")).thenReturn(2L);
        assertThatThrownBy(() -> service.create(credential(userId, tenantId, "STAFF", null), request))
                .isInstanceOfSatisfying(IdentityOperationException.class,
                        exception -> assertThat(exception.reason()).isEqualTo("BRANCH_PLAN_LIMIT_REACHED"));
        when(branches.existsByTenantIdAndBranchCodeIgnoreCase(tenantId, "CN-02")).thenReturn(true);
        assertThatThrownBy(() -> service.create(credential(userId, tenantId, "STAFF", null), request))
                .isInstanceOfSatisfying(IdentityOperationException.class,
                        exception -> assertThat(exception.status()).isEqualTo(409));
    }

    @Test
    void cannotCreateABranchForATenantOwnedBySomeoneElse() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        when(users.findById(userId)).thenReturn(Optional.of(User.builder()
                .id(userId).roleCode("OWNER").status(UserStatus.ACTIVE).build()));
        when(tenants.findLockedById(tenantId))
                .thenReturn(Optional.of(Tenant.builder().id(tenantId).ownerId(UUID.randomUUID()).build()));
        var request = new CreateBranchRequest("CN-02", "Chi nhánh 02", null, null);

        assertThatThrownBy(() -> service.create(credential(userId, tenantId, "STAFF", null), request))
                .isInstanceOfSatisfying(IdentityOperationException.class,
                        exception -> assertThat(exception.status()).isEqualTo(403));
        verifyNoInteractions(branches, tokens);
    }

    @Test
    void revokeDuringIssuancePreventsReturningReplacement() throws Exception {
        UUID id = UUID.randomUUID(), tenant = UUID.randomUUID(), branch = UUID.randomUUID();
        String authorization = credential(id, tenant, "STAFF", null);
        User owner =
                User.builder()
                        .id(id)
                        .tenantId(tenant)
                        .roleCode("OWNER")
                        .status(UserStatus.ACTIVE)
                        .build();
        when(users.findById(id)).thenReturn(Optional.of(owner));
        when(tenants.findLockedById(tenant))
                .thenReturn(Optional.of(Tenant.builder().id(tenant).ownerId(id).build()));
        Branch target = Branch.builder().id(branch).tenantId(tenant).build();
        when(branches.findForUpdateByIdAndTenantId(branch, tenant)).thenReturn(Optional.of(target));
        when(tokens.generateOwnerBranchToken(owner, tenant, branch))
                .thenReturn("not-returned-after-revoke");
        when(verification.verify(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new AccessVerificationService.Decision("digest", "context", 1000))
                .thenThrow(new RevocationOperationException(401));
        assertThatThrownBy(() -> service.select(authorization, branch))
                .isInstanceOf(RevocationOperationException.class);
    }
}
