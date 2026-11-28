package com.bf.gateway.filter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import com.bf.gateway.security.AccessVerificationClient;
import static org.mockito.Mockito.lenient;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Instant;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import reactor.netty.http.client.HttpClient;
import reactor.netty.http.server.HttpServer;
import reactor.netty.DisposableServer;
import reactor.netty.http.client.HttpClientRequest;
import reactor.netty.Connection;
import static org.mockito.Mockito.mock;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Unit Test: JwtAuthGlobalFilter - Xác thực & Thu hồi phiên")
class JwtAuthGlobalFilterTest {

    @Mock
    private ReactiveJwtDecoder jwtDecoder;

    @Mock
    private AccessVerificationClient verification;

    @Mock
    private ReactiveStringRedisTemplate redisTemplate;

    @Mock
    private ReactiveValueOperations<String, String> valueOperations;

    @Mock
    private GatewayFilterChain chain;

    private JwtAuthGlobalFilter filter;

    @BeforeEach
    void setUp() {
        lenient().when(verification.verifyUntil(any(),any(),any())).thenAnswer(call->Mono.just(System.nanoTime()+1_000_000_000L));

        filter = new JwtAuthGlobalFilter(verification, jwtDecoder, redisTemplate);
        ReflectionTestUtils.setField(filter, "authEnabled", true);
        ReflectionTestUtils.setField(filter, "internalSecretKey", "test-internal-secret");
    }

    @Test
    @DisplayName("Whitelist: Đường dẫn đăng ký không yêu cầu token")
    void whitelistPath_Registration_PassesWithoutToken() {
        MockServerHttpRequest request = MockServerHttpRequest.get("/api/v1/auth/registration/check-slug?slug=store1")
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        when(chain.filter(any())).thenReturn(Mono.empty());

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        verify(chain).filter(any());
    }

    @Test
    @DisplayName("Protected: Thiếu Authorization header -> Trả về 401")
    void protectedPath_MissingAuthorizationHeader_Returns401() {
        MockServerHttpRequest request = MockServerHttpRequest.get("/api/v1/products")
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(chain, never()).filter(any());
    }

    @Test
    @DisplayName("Redis Blacklist: Token nằm trong danh sách đen -> Trả về 401")
    void tokenInBlacklist_Returns401() {
        when(verification.verifyUntil(any(),any(),any())).thenReturn(Mono.error(new AccessVerificationClient.Denied(401)));

        String token = "sample.jwt.token";
        String jti = UUID.randomUUID().toString();
        Jwt jwt = Jwt.withTokenValue(token)
                .header("alg", "RS256")
                .subject("user-1")
                .claim("jti", jti)
                .claim("tenant_id", "tenant-1")
                .claim("role", "OWNER")
                .build();

        when(jwtDecoder.decode(token)).thenReturn(Mono.just(jwt));

        MockServerHttpRequest request = MockServerHttpRequest.get("/api/v1/products")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(chain, never()).filter(any());
    }

    @Test
    @DisplayName("User đổi mật khẩu: Token cũ có iat <= revoked_at -> Trả về 401")
    void userPasswordChanged_TokenOld_Returns401() {
        when(verification.verifyUntil(any(),any(),any())).thenReturn(Mono.error(new AccessVerificationClient.Denied(401)));

        String token = "old.jwt.token";
        String jti = UUID.randomUUID().toString();
        String userId = "user-123";
        Instant issuedAt = Instant.now().minusSeconds(100);
        long revokedAt = Instant.now().getEpochSecond(); // Mật khẩu đổi sau khi token sinh ra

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

        MockServerHttpRequest request = MockServerHttpRequest.get("/api/v1/products")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(chain, never()).filter(any());
    }

    @Test
    @DisplayName("User đổi mật khẩu: Token mới có iat > revoked_at -> Cho phép truy cập")
    void userPasswordChanged_TokenNew_AllowsAccess() {
        String token = "new.jwt.token";
        String jti = UUID.randomUUID().toString();
        String userId = "user-123";
        long revokedAt = Instant.now().minusSeconds(100).getEpochSecond();
        Instant issuedAt = Instant.now(); // Token sinh ra sau khi đổi mật khẩu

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
        when(chain.filter(any())).thenReturn(Mono.empty());

        MockServerHttpRequest request = MockServerHttpRequest.get("/api/v1/products")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        verify(chain).filter(any());
    }

    @Test
    @DisplayName("Tenant bị khóa trên nền tảng: Token có iat <= tenant revoked_at -> Trả về 403 Forbidden")
    void tenantSuspended_BlocksRequestWith403() {
        when(verification.verifyUntil(any(),any(),any())).thenReturn(Mono.error(new AccessVerificationClient.Denied(403)));

        String token = "tenant.locked.token";
        String jti = UUID.randomUUID().toString();
        String userId = "user-456";
        String tenantId = "tenant-locked-99";
        Instant issuedAt = Instant.now().minusSeconds(50);
        long tenantRevokedAt = Instant.now().getEpochSecond();

        Jwt jwt = Jwt.withTokenValue(token)
                .header("alg", "RS256")
                .subject(userId)
                .claim("jti", jti)
                .claim("tenant_id", tenantId)
                .claim("role", "CASHIER")
                .issuedAt(issuedAt)
                .expiresAt(Instant.now().plusSeconds(3600))
                .build();

        when(jwtDecoder.decode(token)).thenReturn(Mono.just(jwt));

        MockServerHttpRequest request = MockServerHttpRequest.get("/api/v1/products")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(chain, never()).filter(any());
    }

    @Test
    @DisplayName("SUPER_ADMIN platform token: Cho phép truy cập không bắt buộc tenant_id")
    void platformAdmin_WithoutTenantId_AllowsAccess() {
        String token = "superadmin.jwt.token";
        String jti = UUID.randomUUID().toString();
        String adminId = "admin-001";
        Instant issuedAt = Instant.now();

        Jwt jwt = Jwt.withTokenValue(token)
                .header("alg", "RS256")
                .subject(adminId)
                .claim("jti", jti)
                .claim("role", "SUPER_ADMIN")
                .claim("is_platform_admin", true)
                .issuedAt(issuedAt)
                .expiresAt(Instant.now().plusSeconds(3600))
                .build();

        when(jwtDecoder.decode(token)).thenReturn(Mono.just(jwt));
        when(chain.filter(any())).thenReturn(Mono.empty());

        MockServerHttpRequest request = MockServerHttpRequest.get("/api/v1/platform/tenants")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        verify(chain).filter(any());
    }

    @Test
    @DisplayName("Whitelist: Endpoint đăng nhập nền tảng không yêu cầu token")
    void whitelistPath_PlatformAuthLogin_PassesWithoutToken() {
        MockServerHttpRequest request = MockServerHttpRequest.post("/api/v1/platform/auth/login")
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        when(chain.filter(any())).thenReturn(Mono.empty());

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        verify(chain).filter(any());
    }

    @Test
    @DisplayName("Whitelist: Endpoint xác thực 2FA nền tảng không yêu cầu token")
    void whitelistPath_PlatformAuthVerify2fa_PassesWithoutToken() {
        MockServerHttpRequest request = MockServerHttpRequest.post("/api/v1/platform/auth/verify-2fa")
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        when(chain.filter(any())).thenReturn(Mono.empty());

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        verify(chain).filter(any());
    }

    @Test
    @DisplayName("Tenant bị khóa trên nền tảng: Token mới có iat > tenant revoked_at -> Cho phép truy cập")
    void tenantSuspended_NewTokenAfterRevocation_AllowsAccess() {
        String token = "tenant.new.token";
        String jti = UUID.randomUUID().toString();
        String userId = "user-456";
        String tenantId = "tenant-unlocked-99";
        long tenantRevokedAt = Instant.now().minusSeconds(100).getEpochSecond();
        Instant issuedAt = Instant.now();

        Jwt jwt = Jwt.withTokenValue(token)
                .header("alg", "RS256")
                .subject(userId)
                .claim("jti", jti)
                .claim("tenant_id", tenantId)
                .claim("role", "CASHIER")
                .issuedAt(issuedAt)
                .expiresAt(Instant.now().plusSeconds(3600))
                .build();

        when(jwtDecoder.decode(token)).thenReturn(Mono.just(jwt));
        when(chain.filter(any())).thenReturn(Mono.empty());

        MockServerHttpRequest request = MockServerHttpRequest.get("/api/v1/products")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        verify(chain).filter(any());
    }
    @Test void unavailableDecoderAuthorityReturns503WithExistingEnvelope() {
        var exchange=MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/products")
                .header(HttpHeaders.AUTHORIZATION,"Bearer synthetic-fixture"));
        when(jwtDecoder.decode("synthetic-fixture")).thenReturn(Mono.error(new JwtException("Synthetic JWKS dependency unavailable")));
        StepVerifier.create(filter.filter(exchange,chain)).verifyComplete();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        StepVerifier.create(exchange.getResponse().getBodyAsString()).assertNext(body->
                assertThat(body).contains("\"timestamp\"","\"path\":\"/api/v1/products\"","\"status\":503")).verifyComplete();
        verify(chain,never()).filter(any());verify(verification,never()).verifyUntil(any(),any(),any());
    }
    @Test void invalidCredentialDecodeRemains401() {
        var exchange=MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/products")
                .header(HttpHeaders.AUTHORIZATION,"Bearer synthetic-invalid"));
        when(jwtDecoder.decode("synthetic-invalid")).thenReturn(Mono.error(new BadJwtException("Invalid signature")));
        StepVerifier.create(filter.filter(exchange,chain)).verifyComplete();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(chain,never()).filter(any());verify(verification,never()).verifyUntil(any(),any(),any());
    }

    private MockServerWebExchange dispatchFixture() {
        when(jwtDecoder.decode("dispatch-fixture")).thenReturn(Mono.just(Jwt.withTokenValue("dispatch-fixture")
                .header("alg","RS256").subject("fixture-user").claim("tenant_id","fixture-tenant").claim("role","OWNER").build()));
        return MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/products")
                .header(HttpHeaders.AUTHORIZATION,"Bearer dispatch-fixture"));
    }
    @Test void connectionQueueCannotExtendAdmissionDeadline() {
        var exchange=dispatchFixture();when(chain.filter(any())).thenReturn(Mono.never());
        StepVerifier.withVirtualTime(()->filter.filter(exchange,chain)).thenAwait(Duration.ofSeconds(2)).verifyComplete();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }
    @Test void actualNettyDispatchPreservesContextAndAllowsAdmittedSlowResponse() {
        DisposableServer server = HttpServer.create().host("127.0.0.1").port(0)
                .handle((request, response) -> response.sendString(
                        Mono.delay(Duration.ofMillis(1400)).map(ignored -> "admitted-response")))
                .bindNow(Duration.ofSeconds(10));
        try {
            var exchange = dispatchFixture();
            HttpClient client = filter.admissionDispatchCustomizer().customize(HttpClient.create());
            AtomicReference<String> response = new AtomicReference<>();
            when(chain.filter(any())).thenReturn(client.get()
                    .uri("http://127.0.0.1:" + server.port() + "/owned-admission-probe")
                    .responseSingle((reply, body) -> body.asString()).doOnNext(response::set).then());
            StepVerifier.create(filter.filter(exchange, chain)).expectComplete().verify(Duration.ofSeconds(5));
            assertThat(response.get()).isEqualTo("admitted-response");
            assertThat(exchange.getResponse().getStatusCode()).isNull();
        } finally {
            server.disposeNow(Duration.ofSeconds(10));
        }
    }

    @Test void admittedBusinessResponseIsNotCancelledByAdmissionTimer() {
        var exchange=dispatchFixture();HttpClient transport=mock(HttpClient.class);
        HttpClientRequest request=mock(HttpClientRequest.class);
        AtomicReference<BiConsumer<? super HttpClientRequest,? super Connection>> prepared=new AtomicReference<>();
        when(transport.doOnRequest(any())).thenAnswer(call->{prepared.set(call.getArgument(0));return transport;});
        filter.admissionDispatchCustomizer().customize(transport);
        when(chain.filter(any())).thenReturn(Mono.deferContextual(context->{
            when(request.currentContextView()).thenReturn(context);prepared.get().accept(request,null);
            return Mono.delay(Duration.ofSeconds(2)).then();
        }));
        StepVerifier.withVirtualTime(()->filter.filter(exchange,chain)).thenAwait(Duration.ofSeconds(3)).verifyComplete();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

}
