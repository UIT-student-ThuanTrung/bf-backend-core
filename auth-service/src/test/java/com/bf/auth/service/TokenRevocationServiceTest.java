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

        RsaKeyProvider rsaKeyProvider = org.mockito.Mockito.mock(RsaKeyProvider.class);
        when(rsaKeyProvider.getPrivateKey()).thenReturn((RSAPrivateKey) keyPair.getPrivate());

        JwtProperties jwtProperties = new JwtProperties();
        jwtProperties.setIssuer("bf-auth-service");
        jwtProperties.setKeyId("test-key-id");
        jwtProperties.setExpirationSeconds(3600);

        JwtTokenServiceImpl jwtTokenService = new JwtTokenServiceImpl(jwtProperties, rsaKeyProvider);

        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        User user = User.builder()
                .id(UUID.randomUUID())
                .username("test_user")
                .fullName("Test User")
                .roleCode("OWNER")
                .status(UserStatus.ACTIVE)
                .createdAt(Instant.now())
                .build();

        String token = jwtTokenService.generateStaffToken(user, UUID.randomUUID(), 3600L);
        SignedJWT signedJWT = SignedJWT.parse(token);
        String jti = signedJWT.getJWTClaimsSet().getJWTID();

        tokenRevocationService.revokeToken(token);

        verify(valueOperations).set(eq("blacklist:token:" + jti), eq("revoked"), any(Duration.class));
    }

    @Test
    @DisplayName("Kiểm tra token đã bị thu hồi qua Redis")
    void isTokenRevoked_ChecksRedisKey() {
        String jti = "sample-jti-123";
        when(redisTemplate.hasKey("blacklist:token:" + jti)).thenReturn(true);

        boolean isRevoked = tokenRevocationService.isTokenRevoked(jti);

        assertThat(isRevoked).isTrue();
    }

    @Test
    @DisplayName("Thu hồi toàn bộ phiên của User qua Redis")
    void revokeAllUserTokens_SetsRedisTimestamp() {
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
        long oldTokenIat = revokedAt - 60; // Token sinh ra 60s trước khi đổi mật khẩu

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
}
