package com.bf.gateway;

import org.junit.jupiter.api.BeforeEach;
import com.bf.gateway.security.AccessVerificationClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.contract.stubrunner.spring.AutoConfigureStubRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "stubrunner.ids=com.bf:catalog-service:+:stubs:8081",
                "stubrunner.stubs-mode=LOCAL",
                "gateway.auth.enabled=true"
        }
)
@AutoConfigureStubRunner
@Import(GatewayJwtAuthenticationIntegrationTest.TestSecurityConfig.class)
public class GatewayJwtAuthenticationIntegrationTest {
    @MockitoBean
    private AccessVerificationClient verification;

    private static final String PRODUCT_URI = "/api/v1/products/f5a6b7c8-7c2b-4c71-a7a3-e857f2a35344";

    @LocalServerPort
    private int port;

    private WebTestClient webTestClient;

    @BeforeEach
    public void setup() {
        when(verification.verifyUntil(any(), any(), any())).thenAnswer(c -> "missing-tenant-token".equals(c.getArgument(0))
                ? Mono.error(new AccessVerificationClient.Denied(401)) : Mono.just(System.nanoTime() + TimeUnit.MINUTES.toNanos(5)));

        this.webTestClient = WebTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(30))
                .build();
    }

    @Test
    @DisplayName("Security 1: Chặn truy cập Protected Endpoint khi không có Authorization Header với HTTP 401")
    public void testProtectedEndpointWithoutTokenReturns401() {
        webTestClient.get()
                .uri(PRODUCT_URI)
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(401)
                .jsonPath("$.error").isEqualTo("Unauthorized")
                .jsonPath("$.message").value(msg -> assertThat(msg.toString()).contains("Missing or malformed Authorization header"));
    }

    @Test
    @DisplayName("Security 2: Chặn truy cập khi Authorization Header không đúng định dạng Bearer")
    public void testProtectedEndpointWithInvalidBearerFormatReturns401() {
        webTestClient.get()
                .uri(PRODUCT_URI)
                .header(HttpHeaders.AUTHORIZATION, "Basic YWRtaW46cGFzc3dvcmQ=")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody()
                .jsonPath("$.status").isEqualTo(401)
                .jsonPath("$.message").value(msg -> assertThat(msg.toString()).contains("Expected 'Bearer <token>'"));
    }

    @Test
    @DisplayName("Security 3: Chặn truy cập khi Token giả mạo hoặc chữ ký không hợp lệ")
    public void testProtectedEndpointWithInvalidTokenReturns401() {
        webTestClient.get()
                .uri(PRODUCT_URI)
                .header(HttpHeaders.AUTHORIZATION, "Bearer invalid-token")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody()
                .jsonPath("$.status").isEqualTo(401)
                .jsonPath("$.message").value(msg -> assertThat(msg.toString()).contains("Invalid or expired token"));
    }

    @Test
    @DisplayName("Security 4: Chặn truy cập khi Token thiếu claim bắt buộc 'tenant_id'")
    public void testProtectedEndpointWithMissingTenantClaimReturns401() {
        webTestClient.get()
                .uri(PRODUCT_URI)
                .header(HttpHeaders.AUTHORIZATION, "Bearer missing-tenant-token")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody()
                .jsonPath("$.status").isEqualTo(401)
                .jsonPath("$.message").value(msg -> assertThat(msg.toString()).contains("missing 'tenant_id' claim"));
    }

    @Test
    @DisplayName("Security 5: Cho phép truy cập Whitelist công khai không cần Token")
    public void testPublicEndpointPassesWithoutToken() {
        webTestClient.get()
                .uri("/v3/api-docs/catalog-service")
                .exchange()
                .expectStatus().isNotFound(); // Không bị chặn 401 Unauthorized tại Gateway, đi tới WireMock stub
    }

    @Test
    @DisplayName("Security 6: Token hợp lệ -> Gateway giải mã, bóc tách và làm giàu Header X-Tenant-Id downstream")
    public void testValidTokenEnrichesTenantHeaderDownstream() {
        webTestClient.get()
                .uri(PRODUCT_URI)
                .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token")
                .accept(MediaType.APPLICATION_JSON)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.success").isEqualTo(true)
                .jsonPath("$.data.id").isEqualTo("f5a6b7c8-7c2b-4c71-a7a3-e857f2a35344");
    }

    @Test
    @DisplayName("Security 7: Chống tấn công giả mạo Header (Spoofing) - Gateway loại bỏ X-Tenant-Id rác và ghi đè bằng Tenant từ Token")
    public void testHeaderSpoofingAttemptIsSanitizedAndOverwritten() {
        // Client cố tình gửi X-Tenant-Id của quán khác
        String maliciousTenantId = "00000000-0000-0000-0000-000000000000";

        webTestClient.get()
                .uri(PRODUCT_URI)
                .header(HttpHeaders.AUTHORIZATION, "Bearer valid-token")
                .header("X-Tenant-Id", maliciousTenantId)
                .header("X-User-Role", "SUPER_ADMIN")
                .accept(MediaType.APPLICATION_JSON)
                .exchange()
                .expectStatus().isOk() // Stub catalog chỉ chấp nhận tenant 'e27bb998-...', chứng minh maliciousTenantId đã bị Gateway ghi đè
                .expectBody()
                .jsonPath("$.success").isEqualTo(true)
                .jsonPath("$.data.tenantId").isEqualTo("e27bb998-7c2b-4c71-a7a3-e857f2a35349");
    }

    @Test
    @DisplayName("Security 8: Whitelist Platform Auth: /api/v1/platform/auth/login không yêu cầu Token")
    public void testPlatformAuthWhitelistPassesWithoutToken() {
        webTestClient.post()
                .uri("/api/v1/platform/auth/login")
                .exchange()
                .expectStatus().value(status -> assertThat(status).isNotEqualTo(401));
    }

    @Test
    @DisplayName("Security 9: Token SUPER_ADMIN không cần claim tenant_id vẫn vượt qua Gateway Auth")
    public void testSuperAdminTokenWithoutTenantIdPassesAuth() {
        webTestClient.get()
                .uri("/api/v1/platform/tenants")
                .header(HttpHeaders.AUTHORIZATION, "Bearer super-admin-token")
                .exchange()
                .expectStatus().value(status -> assertThat(status).isNotEqualTo(401));
    }

    @TestConfiguration
    static class TestSecurityConfig {

        @Bean
        @Primary
        public ReactiveJwtDecoder testReactiveJwtDecoder() {
            return new ReactiveJwtDecoder() {
                @Override
                public Mono<Jwt> decode(String token) throws JwtException {
                    if ("invalid-token".equals(token)) {
                        return Mono.error(new BadJwtException("Signature verification failed"));
                    }
                    if ("missing-tenant-token".equals(token)) {
                        Jwt jwt = Jwt.withTokenValue(token)
                                .header("alg", "RS256")
                                .subject("user-999")
                                .claim("role", "STAFF")
                                .issuedAt(Instant.now())
                                .expiresAt(Instant.now().plusSeconds(3600))
                                .build();
                        return Mono.just(jwt);
                    }
                    if ("valid-token".equals(token)) {
                        Jwt jwt = Jwt.withTokenValue(token)
                                .header("alg", "RS256")
                                .subject("user-owner-123")
                                .claim("tenant_id", "e27bb998-7c2b-4c71-a7a3-e857f2a35349")
                                .claim("role", "OWNER")
                                .issuedAt(Instant.now())
                                .expiresAt(Instant.now().plusSeconds(3600))
                                .build();
                        return Mono.just(jwt);
                    }
                    if ("super-admin-token".equals(token)) {
                        Jwt jwt = Jwt.withTokenValue(token)
                                .header("alg", "RS256")
                                .subject("superadmin-1")
                                .claim("role", "SUPER_ADMIN")
                                .claim("is_platform_admin", true)
                                .issuedAt(Instant.now())
                                .expiresAt(Instant.now().plusSeconds(3600))
                                .build();
                        return Mono.just(jwt);
                    }
                    return Mono.error(new BadJwtException("Unrecognized token in test"));
                }
            };
        }
    }
}
