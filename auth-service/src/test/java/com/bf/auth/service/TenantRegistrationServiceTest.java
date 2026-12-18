package com.bf.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bf.auth.dto.request.CreateStoreRequest;
import com.bf.auth.dto.request.RegisterAccountRequest;
import com.bf.auth.entity.Branch;
import com.bf.auth.entity.Role;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.UserRole;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.mapper.TenantRegistrationMapper;
import com.bf.auth.repository.BranchRepository;
import com.bf.auth.repository.RoleRepository;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.repository.UserRoleRepository;
import com.bf.auth.service.impl.TenantRegistrationServiceImpl;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.UnauthorizedException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

@ExtendWith(MockitoExtension.class)
class TenantRegistrationServiceTest {
    @Mock UserRepository users;
    @Mock TenantRepository tenants;
    @Mock RoleRepository roles;
    @Mock UserRoleRepository memberships;
    @Mock BranchRepository branches;
    @Mock PasswordEncoder passwords;
    @Mock IdentityChallengeStore challenges;
    @Mock AuthIdentityTransactions transactions;
    final IdentityProofs proofs = new IdentityProofs();
    TenantRegistrationServiceImpl service;
    UUID userId, tenantId;
    String proof;
    CreateStoreRequest request;
    User pending;

    @BeforeEach
    void setup() {
        userId = UUID.randomUUID();
        tenantId = UUID.randomUUID();
        proof = proofs.issue();
        pending =
                User.builder()
                        .id(userId)
                        .username("owner@example.invalid")
                        .email("owner@example.invalid")
                        .fullName("Owner")
                        .phone("0901234567")
                        .status(UserStatus.PENDING_STORE)
                        .build();
        request = new CreateStoreRequest(userId, "Store", "store-code", "fixture-password");
        service =
                new TenantRegistrationServiceImpl(
                        org.mockito.Mockito.mock(AuthSqlScope.class),
                        users,
                        tenants,
                        roles,
                        memberships,
                        branches,
                        passwords,
                        Mappers.getMapper(TenantRegistrationMapper.class),
                        transactions,
                        challenges,
                        proofs);
        lenient()
                .when(transactions.required(any()))
                .thenAnswer(call -> ((Supplier<?>) call.getArgument(0)).get());
        lenient().when(challenges.now()).thenReturn(Instant.now());
        lenient()
                .when(challenges.find(any(), anyBoolean()))
                .thenReturn(
                        new IdentityChallengeStore.Challenge(
                                proofs.hash(proof),
                                userId,
                                "FIRST_STORE",
                                0,
                                Instant.now().plusSeconds(1800),
                                null,
                                null,
                                null));
        lenient().when(users.lockById(userId)).thenReturn(Optional.of(pending));
    }

    @Test
    void publicStoreCreationWithoutProofCannotMutateAnActiveAccount() {
        pending.setStatus(UserStatus.ACTIVE);
        pending.setRoleCode("STAFF");
        assertThatThrownBy(() -> service.createStore(request))
                .isInstanceOf(UnauthorizedException.class);
        verify(tenants, never()).save(any());
        verify(users, never()).save(any());
        verify(branches, never()).save(any());
    }

    @Test
    void firstStepIssuesOnlyAccountBoundProofWithThirtyMinuteDeadline() {
        when(users.saveAndFlush(any())).thenReturn(pending);
        var start = challenges.now();
        var response =
                service.registerAccount(
                        new RegisterAccountRequest("Owner", "0901234567", "owner@example.invalid"));
        assertThat(response.userId()).isEqualTo(userId);
        assertThat(response.status()).isEqualTo(UserStatus.PENDING_STORE);
        assertThat(response.registrationProof()).hasSize(43);
        assertThat(response.registrationProofExpiresAt()).isEqualTo(start.plusSeconds(1800));
        assertThat(response.toString()).doesNotContain(response.registrationProof());
        verify(challenges)
                .issue(
                        proofs.hash(response.registrationProof()),
                        userId,
                        "FIRST_STORE",
                        0,
                        start.plusSeconds(1800));
    }

    @Test
    void duplicateEmailAndPhoneDoNotIssueProofOrInsertAccount() {
        when(users.existsByEmail("owner@example.invalid")).thenReturn(true);
        assertThatThrownBy(
                        () ->
                                service.registerAccount(
                                        new RegisterAccountRequest(
                                                "Owner", "0901234567", "owner@example.invalid")))
                .isInstanceOf(DuplicateResourceException.class);
        verify(users, never()).saveAndFlush(any());
        verify(challenges, never()).issue(any(), any(), any(), ArgumentMatchers.anyLong(), any());
    }

    @Test
    void duplicatePhoneDoesNotInsertAccount() {
        when(users.existsByPhone("0901234567")).thenReturn(true);
        assertThatThrownBy(
                        () ->
                                service.registerAccount(
                                        new RegisterAccountRequest(
                                                "Owner", "0901234567", "owner@example.invalid")))
                .isInstanceOf(DuplicateResourceException.class);
        verify(users, never()).saveAndFlush(any());
    }

    @Test
    void legitimateFirstStoreCreatesDefaultBranchAndTenantScopedOwner() {
        when(tenants.save(any()))
                .thenReturn(
                        Tenant.builder()
                                .id(tenantId)
                                .tenantCode("store-code")
                                .tenantName("Store")
                                .status(TenantStatus.ACTIVE)
                                .ownerId(userId)
                                .build());
        when(users.save(any())).thenAnswer(call -> call.getArgument(0));
        when(passwords.encode(request.password())).thenReturn("fixture-hash");
        when(roles.findByRoleCode("OWNER"))
                .thenReturn(
                        Optional.of(
                                Role.builder().id(UUID.randomUUID()).roleCode("OWNER").build()));
        var result = service.createStore(request, proof);
        assertThat(result.tenantId()).isEqualTo(tenantId);
        assertThat(result.tenantCode()).isEqualTo("store-code");
        assertThat(result.storeName()).isEqualTo("Store");
        assertThat(result.ownerId()).isEqualTo(userId);
        assertThat(result.userStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(result.roleCode()).isEqualTo("OWNER");
        verify(branches)
                .save(
                        ArgumentMatchers.argThat(
                                (Branch b) -> b.getTenantId().equals(tenantId) && b.isDefault()));
        verify(memberships)
                .saveAndFlush(
                        ArgumentMatchers.argThat(
                                (UserRole r) ->
                                        r.getTenantId().equals(tenantId)
                                                && r.getUserId().equals(userId)));
    }

    @Test
    void missingAccountIsRejectedWithoutMutation() {
        when(users.lockById(userId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.createStore(request, proof))
                .isInstanceOf(IdentityOperationException.class);
        verify(tenants, never()).save(any());
    }

    @Test
    void duplicateTenantCodeDoesNotConsumeProof() {
        when(tenants.existsByTenantCode("store-code")).thenReturn(true);
        assertThatThrownBy(() -> service.createStore(request, proof))
                .isInstanceOf(DuplicateResourceException.class);
        verify(challenges, never())
                .completeRegistration(any(), ArgumentMatchers.anyLong(), any(), any());
        verify(tenants, never()).save(any());
    }

    @Test
    void publicAdditionalStoreIsDeniedAndExistingPasswordPreserved() {
        pending.setStatus(UserStatus.ACTIVE);
        pending.setRoleCode("OWNER");
        pending.setTenantId(tenantId);
        pending.setPasswordHash("existing");
        assertThatThrownBy(() -> service.createStore(request, proof))
                .isInstanceOf(IdentityOperationException.class);
        assertThat(pending.getPasswordHash()).isEqualTo("existing");
        verify(tenants, never()).save(any());
        verify(branches, never()).save(any());
        verify(passwords, never()).encode(any());
    }
}
