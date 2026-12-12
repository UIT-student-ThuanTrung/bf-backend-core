package com.bf.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bf.auth.config.JwtProperties;
import com.bf.auth.config.RsaKeyProvider;
import com.bf.auth.entity.Branch;
import com.bf.auth.entity.User;
import com.bf.auth.exception.RevocationOperationException;
import com.bf.auth.repository.BranchRepository;
import com.bf.auth.repository.UserRoleRepository;
import com.bf.auth.service.impl.JwtTokenServiceImpl;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.SignedJWT;

import org.junit.jupiter.api.Test;

import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

class OwnerBranchTokenTest {
    @Test
    void explicitBranchOverridesHomeAssignmentAndKeepsAuthoritativeRevision() throws Exception {
        UUID tenant = UUID.randomUUID(), selected = UUID.randomUUID();
        User owner =
                User.builder()
                        .id(UUID.randomUUID())
                        .tenantId(tenant)
                        .branchId(UUID.randomUUID())
                        .roleCode("OWNER")
                        .username("owner")
                        .build();
        var store = mock(AccessRevocationStore.class);
        Instant now = Instant.now();
        when(store.issuance(owner.getId(), tenant))
                .thenReturn(new AccessRevocationStore.Snapshot(now, 7, 3L));
        var branches = mock(BranchRepository.class);
        Branch target = Branch.builder().id(selected).status("ACTIVE").build();
        target.setTenantId(tenant);
        when(branches.findByIdAndTenantId(selected, tenant)).thenReturn(Optional.of(target));
        var roles = mock(UserRoleRepository.class);
        when(roles.findRoleCodesByUserId(owner.getId())).thenReturn(List.of("MANAGER", "OWNER"));
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        var keys = mock(RsaKeyProvider.class);
        when(keys.getPrivateKey()).thenReturn((RSAPrivateKey) pair.getPrivate());
        var properties = new JwtProperties();
        properties.setIssuer("bf-auth-service");
        properties.setKeyId("qa");
        var tokens = new JwtTokenServiceImpl(store, properties, keys, roles, branches);
        var jwt = SignedJWT.parse(tokens.generateOwnerBranchToken(owner, tenant, selected));
        assertThat(jwt.verify(new RSASSAVerifier((RSAPublicKey) pair.getPublic()))).isTrue();
        var claims = jwt.getJWTClaimsSet();
        assertThat(claims.getStringClaim("branch_id")).isEqualTo(selected.toString());
        assertThat(claims.getStringClaim("tenant_id")).isEqualTo(tenant.toString());
        assertThat(claims.getStringClaim("role")).isEqualTo("OWNER");
        assertThat(claims.getLongClaim("security_revision")).isEqualTo(7);
        assertThat(claims.getLongClaim("tenant_revision")).isEqualTo(3);
        assertThat(claims.getExpirationTime().getTime() - claims.getIssueTime().getTime())
                .isEqualTo(900000);
        assertThat(owner.getBranchId()).isNotEqualTo(selected);
    }

    @Test
    void staffCannotCallExplicitOwnerIssuer() {
        var tokens = new JwtTokenServiceImpl(null, null, null, null, null);
        assertThatThrownBy(
                        () ->
                                tokens.generateOwnerBranchToken(
                                        User.builder().roleCode("MANAGER").build(),
                                        UUID.randomUUID(),
                                        UUID.randomUUID()))
                .isInstanceOf(RevocationOperationException.class);
    }

    @Test
    void unavailableTargetIsRejectedBeforeIssuance() {
        var branches = mock(BranchRepository.class);
        UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID();
        when(branches.findByIdAndTenantId(branch, tenant)).thenReturn(Optional.empty());
        var tokens = new JwtTokenServiceImpl(null, null, null, null, branches);
        assertThatThrownBy(
                        () ->
                                tokens.generateOwnerBranchToken(
                                        User.builder().roleCode("OWNER").build(), tenant, branch))
                .isInstanceOf(RevocationOperationException.class);
    }
}
