package com.bf.auth.service;

import com.bf.auth.config.JwtProperties;
import com.bf.auth.config.RsaKeyProvider;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.service.impl.JwtTokenServiceImpl;
import com.bf.auth.service.impl.TokenRevocationServiceImpl;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Unit Test: TokenRevocationService với Redis")
class TokenRevocationServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @InjectMocks
    private TokenRevocationServiceImpl tokenRevocationService;

    @Test
    @DisplayName("Thu hồi JWT hợp lệ và lưu vào Redis với TTL")
    void revokeToken_ValidJwt_SavesToRedisWithTtl() throws Exception {
        KeyPairGenerator keyPairGenerator = KeyPairGenerator.getInstance("RSA");
        keyPairGenerator.initialize(2048);
        KeyPair keyPair = keyPairGenerator.generateKeyPair();

        RsaKeyProvider keyProvider = mock(RsaKeyProvider.class);
        when(keyProvider.getPrivateKey()).thenReturn((RSAPrivateKey) keyPair.getPrivate());

        JwtProperties jwtProperties = new JwtProperties();
        jwtProperties.setIssuer("bf-auth-service");
        jwtProperties.setKeyId("test-key-id");
        jwtProperties.setExpirationSeconds(3600);

        JwtTokenServiceImpl tokenService = new JwtTokenServiceImpl(jwtProperties, keyProvider, null, null);

        UUID tenantId = UUID.randomUUID();
        User user = User.builder()
                .id(UUID.randomUUID())
                .tenantId(tenantId)
                .username("cashier01")
                .fullName("Thu ngân 1")
                .roleCode("CASHIER")
                .status(UserStatus.ACTIVE)
                .build();

        String token = tokenService.generateStaffToken(user, tenantId, null);
        SignedJWT parsedJwt = SignedJWT.parse(token);
        String jti = parsedJwt.getJWTClaimsSet().getJWTID();

        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        tokenRevocationService.revokeToken(token);

        verify(valueOperations).set(eq(TokenRevocationServiceImpl.BLACKLIST_PREFIX + jti), eq("revoked"), any(Duration.class));
    }

    @Test
    @DisplayName("Bỏ qua thu hồi khi token không hợp lệ hoặc đã hết hạn")
    void revokeToken_InvalidJwt_LogsWarningAndDoesNotThrow() {
        tokenRevocationService.revokeToken("not.a.valid.jwt");
    }

    @Test
    @DisplayName("Kiểm tra token đã bị thu hồi qua Redis")
    void isTokenRevoked_TokenInRedis_ReturnsTrue() {
        String jti = UUID.randomUUID().toString();
        when(redisTemplate.hasKey(TokenRevocationServiceImpl.BLACKLIST_PREFIX + jti)).thenReturn(true);

        boolean isRevoked = tokenRevocationService.isTokenRevoked(jti);

        assertThat(isRevoked).isTrue();
    }

    @Test
    @DisplayName("Thu hồi toàn bộ phiên của User và ghi timestamp vào Redis")
    void revokeAllUserTokens_WithRedis_SetsRevocationInRedis() {
        UUID userId = UUID.randomUUID();
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        tokenRevocationService.revokeAllUserTokens(userId);

        verify(valueOperations).set(
                eq(TokenRevocationServiceImpl.USER_REVOCATION_PREFIX + userId + ":revoked_at"),
                anyString(),
                eq(Duration.ofSeconds(28800))
        );
    }

    @Test
    @DisplayName("Kiểm tra token của User bị thu hồi khi iat <= revoked_at (Redis)")
    void isUserTokenRevoked_TokenOlderThanRevocation_ReturnsTrue_Redis() {
        UUID userId = UUID.randomUUID();
        long revokedAt = Instant.now().getEpochSecond();
        long oldTokenIat = revokedAt - 100; // Token sinh ra trước khi đổi mật khẩu

        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(TokenRevocationServiceImpl.USER_REVOCATION_PREFIX + userId + ":revoked_at"))
                .thenReturn(String.valueOf(revokedAt));

        boolean isRevoked = tokenRevocationService.isUserTokenRevoked(userId, oldTokenIat);

        assertThat(isRevoked).isTrue();
    }

    @Test
    @DisplayName("Kiểm tra token của User hợp lệ khi iat > revoked_at (Redis)")
    void isUserTokenRevoked_TokenNewerThanRevocation_ReturnsFalse_Redis() {
        UUID userId = UUID.randomUUID();
        long revokedAt = Instant.now().getEpochSecond();
        long newTokenIat = revokedAt + 10; // Token sinh ra sau khi đổi mật khẩu

        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(TokenRevocationServiceImpl.USER_REVOCATION_PREFIX + userId + ":revoked_at"))
                .thenReturn(String.valueOf(revokedAt));

        boolean isRevoked = tokenRevocationService.isUserTokenRevoked(userId, newTokenIat);

        assertThat(isRevoked).isFalse();
    }

    @Test
    @DisplayName("Fallback In-Memory: Thu hồi toàn bộ phiên của User khi không có Redis")
    void revokeAllUserTokens_InMemoryFallback() {
        ReflectionTestUtils.setField(tokenRevocationService, "redisTemplate", null);

        UUID userId = UUID.randomUUID();
        long beforeRevocation = Instant.now().getEpochSecond() - 5;

        tokenRevocationService.revokeAllUserTokens(userId);

        // Token cũ trước khi revoke -> Bị thu hồi
        assertThat(tokenRevocationService.isUserTokenRevoked(userId, beforeRevocation)).isTrue();

        // Token mới sau khi revoke -> Hợp lệ
        long afterRevocation = Instant.now().getEpochSecond() + 100;
        assertThat(tokenRevocationService.isUserTokenRevoked(userId, afterRevocation)).isFalse();
    }

    @Test
    @DisplayName("Thu hồi toàn bộ phiên của Tenant và lưu timestamp vào Redis")
    void revokeTenant_WithRedis_SetsRevocationInRedis() {
        UUID tenantId = UUID.randomUUID();
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        tokenRevocationService.revokeTenant(tenantId);

        verify(valueOperations).set(
                eq(TokenRevocationServiceImpl.TENANT_REVOCATION_PREFIX + tenantId + ":revoked_at"),
                anyString(),
                eq(Duration.ofSeconds(86400))
        );
    }

    @Test
    @DisplayName("Gỡ bỏ thu hồi phiên của Tenant trong Redis khi mở khóa")
    void unrevokeTenant_WithRedis_DeletesKeyInRedis() {
        UUID tenantId = UUID.randomUUID();

        tokenRevocationService.unrevokeTenant(tenantId);

        verify(redisTemplate).delete(TokenRevocationServiceImpl.TENANT_REVOCATION_PREFIX + tenantId + ":revoked_at");
    }

    @Test
    @DisplayName("Kiểm tra token của Tenant bị thu hồi khi iat <= revoked_at")
    void isTenantRevoked_TokenOlderThanRevocation_ReturnsTrue() {
        UUID tenantId = UUID.randomUUID();
        long revokedAt = Instant.now().getEpochSecond();
        long oldTokenIat = revokedAt - 50;

        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(TokenRevocationServiceImpl.TENANT_REVOCATION_PREFIX + tenantId + ":revoked_at"))
                .thenReturn(String.valueOf(revokedAt));

        boolean isRevoked = tokenRevocationService.isTenantRevoked(tenantId, oldTokenIat);

        assertThat(isRevoked).isTrue();
    }

    @Test
    @DisplayName("Fallback In-Memory: Khóa và mở khóa Tenant khi không có Redis")
    void revokeAndUnrevokeTenant_InMemoryFallback() {
        ReflectionTestUtils.setField(tokenRevocationService, "redisTemplate", null);

        UUID tenantId = UUID.randomUUID();
        long tokenIat = Instant.now().getEpochSecond() - 10;

        tokenRevocationService.revokeTenant(tenantId);
        assertThat(tokenRevocationService.isTenantRevoked(tenantId, tokenIat)).isTrue();

        tokenRevocationService.unrevokeTenant(tenantId);
        assertThat(tokenRevocationService.isTenantRevoked(tenantId, tokenIat)).isFalse();
    }

    private static RsaKeyProvider mock(Class<RsaKeyProvider> class1) {
        return org.mockito.Mockito.mock(class1);
    }
}
