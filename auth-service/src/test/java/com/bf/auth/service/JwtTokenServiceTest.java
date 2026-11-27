package com.bf.auth.service;

import com.bf.auth.config.JwtProperties;
import com.bf.auth.exception.RevocationOperationException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.bf.auth.config.RsaKeyProvider;
import com.bf.auth.entity.Branch;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.SubscriptionPlan;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.repository.BranchRepository;
import com.bf.auth.repository.UserRoleRepository;
import com.bf.auth.service.impl.JwtTokenServiceImpl;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Date;
import java.time.Instant;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JwtTokenServiceTest {

    private final AccessRevocationStore accessStore=mock(AccessRevocationStore.class);
    private JwtProperties jwtProperties;
    private JwtTokenService jwtTokenService;

    @Mock
    private RsaKeyProvider rsaKeyProvider;

    private RSAPublicKey publicKey;
    private RSAPrivateKey privateKey;
    private UUID sampleUserId;
    private UUID sampleTenantId;
    private User sampleStaff;

    @BeforeEach
    void setUp() throws Exception {
        lenient().when(accessStore.issuance(any(),any())).thenAnswer(call -> new AccessRevocationStore.Snapshot(Instant.now(),7L,call.getArgument(1)==null?null:3L));
        lenient().when(accessStore.supportDeadline(any(),any(),any())).thenReturn(Instant.now().plusSeconds(7200));
        // Generate test RSA KeyPair
        KeyPairGenerator keyPairGen = KeyPairGenerator.getInstance("RSA");
        keyPairGen.initialize(2048);
        KeyPair keyPair = keyPairGen.generateKeyPair();
        publicKey = (RSAPublicKey) keyPair.getPublic();
        privateKey = (RSAPrivateKey) keyPair.getPrivate();

        jwtProperties = new JwtProperties();
        jwtProperties.setIssuer("bf-auth-service");
        jwtProperties.setExpirationSeconds(28800); // 8 hours
        jwtProperties.setKeyId("bf-auth-key-v1");

        lenient().when(rsaKeyProvider.getPrivateKey()).thenReturn(privateKey);

        jwtTokenService = new JwtTokenServiceImpl(accessStore, jwtProperties, rsaKeyProvider, null, null);

        sampleUserId = UUID.randomUUID();
        sampleTenantId = UUID.randomUUID();
        sampleStaff = User.builder()
                .id(sampleUserId)
                .tenantId(sampleTenantId)
                .username("thungan")
                .fullName("Nguyễn Thị Thu Ngân")
                .roleCode("CASHIER")
                .status(UserStatus.ACTIVE)
                .build();
    }

    @Test
    @DisplayName("JWT: Should generate valid signed RS256 token with required claims")
    void generateStaffToken_Success() throws Exception {
        String token = jwtTokenService.generateStaffToken(sampleStaff, sampleTenantId);

        assertThat(token).isNotBlank();

        SignedJWT signedJWT = SignedJWT.parse(token);

        // Verify Header
        assertThat(signedJWT.getHeader().getAlgorithm().getName()).isEqualTo("RS256");
        assertThat(signedJWT.getHeader().getKeyID()).isEqualTo("bf-auth-key-v1");
        assertThat(signedJWT.getHeader().getType().getType()).isEqualTo("JWT");

        // Verify Signature with Public Key
        RSASSAVerifier verifier = new RSASSAVerifier(publicKey);
        assertThat(signedJWT.verify(verifier)).isTrue();

        // Verify Claims
        var claims = signedJWT.getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo(sampleUserId.toString());
        assertThat(claims.getIssuer()).isEqualTo("bf-auth-service");
        assertThat(claims.getAudience()).containsExactly("bf-table-ws");
        assertThat(claims.getStringClaim("tenant_id")).isEqualTo(sampleTenantId.toString());
        assertThat(claims.getStringClaim("role")).isEqualTo("CASHIER");
        assertThat(claims.getStringClaim("username")).isEqualTo("thungan");
        assertThat(claims.getStringClaim("full_name")).isEqualTo("Nguyễn Thị Thu Ngân");
        assertThat(claims.getJWTID()).isNotBlank();
        assertThat(claims.getIssueTime()).isBeforeOrEqualTo(new Date());
        assertThat(claims.getExpirationTime()).isAfter(new Date());

        long durationSeconds = (claims.getExpirationTime().getTime() - claims.getIssueTime().getTime()) / 1000;
        assertThat(durationSeconds).isEqualTo(28800L);
    }

    @Test
    @DisplayName("JWT: Should support custom token duration configured for shift staff")
    void generateStaffToken_CustomShiftExpiration() throws Exception {
        long customDurationSeconds = 14400L; // 4 hours
        String token = jwtTokenService.generateStaffToken(sampleStaff, sampleTenantId, customDurationSeconds);

        SignedJWT signedJWT = SignedJWT.parse(token);
        var claims = signedJWT.getJWTClaimsSet();

        long durationSeconds = (claims.getExpirationTime().getTime() - claims.getIssueTime().getTime()) / 1000;
        assertThat(durationSeconds).isEqualTo(customDurationSeconds);
    }

    @Test
    @DisplayName("JWT: Should generate Platform Admin token with role SUPER_ADMIN and is_platform_admin claim")
    void generatePlatformAdminToken_Success() throws Exception {
        User admin = User.builder()
                .id(UUID.randomUUID())
                .username("superadmin")
                .fullName("Quản Trị Nền Tảng")
                .roleCode("SUPER_ADMIN")
                .build();

        String token = jwtTokenService.generatePlatformAdminToken(admin);
        assertThat(token).isNotBlank();

        SignedJWT signedJWT = SignedJWT.parse(token);
        var claims = signedJWT.getJWTClaimsSet();

        assertThat(claims.getSubject()).isEqualTo(admin.getId().toString());
        assertThat(claims.getStringClaim("role")).isEqualTo("SUPER_ADMIN");
        assertThat(claims.getBooleanClaim("is_platform_admin")).isTrue();
        assertThat(claims.getStringClaim("tenant_id")).isNull();
        assertThat(claims.getAudience()).isNullOrEmpty();
    }

    @Test
    @DisplayName("JWT: Should generate delegated support access token with target tenant_id and support claims")
    void generateSupportAccessToken_Success() throws Exception {
        User admin = User.builder()
                .id(UUID.randomUUID())
                .username("superadmin")
                .fullName("Quản Trị Nền Tảng")
                .roleCode("SUPER_ADMIN")
                .build();

        Tenant targetTenant = Tenant.builder()
                .id(UUID.randomUUID())
                .tenantCode("trasuatac")
                .tenantName("Trà Sữa Tắc Platform")
                .status(TenantStatus.ACTIVE)
                .subscriptionPlan(SubscriptionPlan.STARTER)
                .build();

        UUID sessionId = UUID.randomUUID();
        String ticketNumber = "TICKET-12345";
        long durationSeconds = 1800L;

        String token = jwtTokenService.generateSupportAccessToken(admin, targetTenant, ticketNumber, sessionId, durationSeconds);
        assertThat(token).isNotBlank();

        SignedJWT signedJWT = SignedJWT.parse(token);
        var claims = signedJWT.getJWTClaimsSet();

        assertThat(claims.getSubject()).isEqualTo(admin.getId().toString());
        assertThat(claims.getStringClaim("role")).isEqualTo("SUPER_ADMIN");
        assertThat(claims.getStringClaim("tenant_id")).isEqualTo(targetTenant.getId().toString());
        assertThat(claims.getStringClaim("tenant_code")).isEqualTo("trasuatac");
        assertThat(claims.getBooleanClaim("is_platform_admin")).isTrue();
        assertThat(claims.getBooleanClaim("is_support_access")).isTrue();
        assertThat(claims.getStringClaim("support_ticket")).isEqualTo(ticketNumber);
        assertThat(claims.getStringClaim("support_session_id")).isEqualTo(sessionId.toString());
        assertThat(claims.getAudience()).isNullOrEmpty();

        long actualDuration = (claims.getExpirationTime().getTime() - claims.getIssueTime().getTime()) / 1000;
        assertThat(actualDuration).isEqualTo(durationSeconds);
    }

    @Test
    void staffTokenHasConfiguredAudienceAndSignedBranchScope() throws Exception {
        UUID branch = UUID.randomUUID();
        BranchRepository branches = mock(BranchRepository.class);
        UserRoleRepository roles = mock(UserRoleRepository.class);
        when(branches.findByTenantIdAndIsDefaultTrue(sampleTenantId))
                .thenReturn(Optional.of(Branch.builder().id(branch).build()));
        when(roles.findRoleCodesByUserId(sampleUserId)).thenReturn(List.of("CASHIER"));
        jwtProperties.setTableWebsocketAudience("test-table-ws");
        JwtTokenService issuer = new JwtTokenServiceImpl(accessStore, jwtProperties, rsaKeyProvider, roles, branches);
        SignedJWT token = SignedJWT.parse(issuer.generateStaffToken(sampleStaff, sampleTenantId));
        assertThat(token.verify(new RSASSAVerifier(publicKey))).isTrue();
        assertThat(token.getJWTClaimsSet().getAudience()).containsExactly("test-table-ws");
        assertThat(token.getJWTClaimsSet().getStringClaim("branch_id")).isEqualTo(branch.toString());
        assertThat(token.getJWTClaimsSet().getStringClaim("tenant_id")).isEqualTo(sampleTenantId.toString());
        assertThat(token.getJWTClaimsSet().getSubject()).isEqualTo(sampleUserId.toString());
    }
    @Test void unavailableIssuanceAuthorityPreserves503InsteadOfBecoming500() {
        when(accessStore.issuance(sampleUserId,sampleTenantId)).thenThrow(new RevocationOperationException(503));
        assertThatThrownBy(()->jwtTokenService.generateStaffToken(sampleStaff,sampleTenantId))
                .isInstanceOfSatisfying(RevocationOperationException.class,error->assertThat(error.status()).isEqualTo(503));
    }

}
