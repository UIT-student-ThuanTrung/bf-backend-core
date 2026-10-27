package com.bf.gateway.filter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Unit Test: JwtAuthGlobalFilter - Xác thực & Thu hồi phiên")
class JwtAuthGlobalFilterTest {

    @Mock
    private ReactiveJwtDecoder jwtDecoder;

    @Mock
    private ReactiveStringRedisTemplate redisTemplate;

    @Mock
    private ReactiveValueOperations<String, String> valueOperations;

    @Mock
    private GatewayFilterChain chain;

    private JwtAuthGlobalFilter filter;

    @BeforeEach
    void setUp() {
        filter = new JwtAuthGlobalFilter(jwtDecoder, redisTemplate);
        ReflectionTestUtils.setField(filter, "authEnabled", true);
        ReflectionTestUtils.setField(filter, "internalSecretKey", "test-internal-secret");
    }

    @Test
    @DisplayName("Token bị thu hồi qua JTI blacklist -> Trả về 401")
    void testJtiRevoked_Returns401() {
        String token = "valid-format-token";
        String jti = "revoked-jti-123";

        Jwt jwt = Jwt.withTokenValue(token)
                .header("alg", "RS256")
                .subject("user-1")
                .claim("jti", jti)
                .claim("tenant_id", "tenant-1")
                .claim("role", "OWNER")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(3600))
                .build();

        when(jwtDecoder.decode(token)).thenReturn(Mono.just(jwt));
        when(redisTemplate.hasKey(JwtAuthGlobalFilter.BLACKLIST_PREFIX + jti)).thenReturn(Mono.just(true));

        MockServerHttpRequest request = MockServerHttpRequest.get("/api/v1/products")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("User đổi mật khẩu: Token có iat <= revoked_at -> Trả về 401")
    void testUserSessionRevoked_OlderToken_Returns401() {
        String token = "valid-token";
        String jti = "active-jti";
        String userId = "user-123";
        long now = Instant.now().getEpochSecond();
        Instant issuedAt = Instant.ofEpochSecond(now - 120); // Token cấp trước khi đổi mật khẩu

        Jwt jwt = Jwt.withTokenValue(token)
                .header("alg", "RS256")
                .subject(userId)
                .claim("jti", jti)
                .claim("tenant_id", "tenant-1")
                .claim("role", "OWNER")
                .issuedAt(issuedAt)
                .expiresAt(Instant.now().plusSeconds(3600))
                .build();

        when(jwtDecoder.decode(token)).thenReturn(Mono.just(jwt));
        when(redisTemplate.hasKey(JwtAuthGlobalFilter.BLACKLIST_PREFIX + jti)).thenReturn(Mono.just(false));
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(JwtAuthGlobalFilter.USER_REVOCATION_PREFIX + userId + ":revoked_at"))
                .thenReturn(Mono.just(String.valueOf(now))); // Revoked lúc 'now'

        MockServerHttpRequest request = MockServerHttpRequest.get("/api/v1/products")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("User đổi mật khẩu: Token mới có iat > revoked_at -> Cho phép truy cập")
    void testUserSessionRevoked_NewerToken_AllowsAccess() {
        String token = "valid-token";
        String jti = "active-jti";
        String userId = "user-123";
        long revokedAt = Instant.now().getEpochSecond() - 30;
        Instant issuedAt = Instant.now(); // Token cấp sau khi đổi mật khẩu

        Jwt jwt = Jwt.withTokenValue(token)
                .header("alg", "RS256")
                .subject(userId)
                .claim("jti", jti)
                .claim("tenant_id", "tenant-1")
                .claim("role", "OWNER")
                .issuedAt(issuedAt)
                .expiresAt(Instant.now().plusSeconds(3600))
                .build();

        when(jwtDecoder.decode(token)).thenReturn(Mono.just(jwt));
        when(redisTemplate.hasKey(JwtAuthGlobalFilter.BLACKLIST_PREFIX + jti)).thenReturn(Mono.just(false));
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(JwtAuthGlobalFilter.USER_REVOCATION_PREFIX + userId + ":revoked_at"))
                .thenReturn(Mono.just(String.valueOf(revokedAt)));
        when(chain.filter(any())).thenReturn(Mono.empty());

        MockServerHttpRequest request = MockServerHttpRequest.get("/api/v1/products")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        verify(chain).filter(any());
    }
}
