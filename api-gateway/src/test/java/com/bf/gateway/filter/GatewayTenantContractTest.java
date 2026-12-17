package com.bf.gateway.filter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import com.bf.gateway.security.AccessVerificationClient;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Mono;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpMethod;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GatewayTenantContractTest {
    @Mock
    private ReactiveJwtDecoder jwtDecoder;

    @Mock
    private AccessVerificationClient verification;

    @Mock
    private ReactiveStringRedisTemplate redisTemplate;

    private JwtAuthGlobalFilter filter;

    @BeforeEach
    void setUp() {
        when(verification.verifyUntil(any(), any(), any()))
                .thenAnswer(call -> Mono.just(System.nanoTime() + 1_000_000_000L));

        filter = new JwtAuthGlobalFilter(verification, jwtDecoder, redisTemplate);
        ReflectionTestUtils.setField(filter, "authEnabled", true);
        ReflectionTestUtils.setField(filter, "internalSecretKey", "test-internal-secret");
    }

    @Test
    void forwardsOnlyVerifiedIdentityAcrossTheGatewayContract() throws Exception {
        // Snapshot of gateway.json (Docs #88). This exercises the filter, not downstream authorization.
        List<String> routes;
        try (var input = new BufferedReader(new InputStreamReader(Objects.requireNonNull(
                getClass().getResourceAsStream("/us19-gateway-routes.txt")), StandardCharsets.UTF_8))) {
            routes = input.lines().toList();
        }
        assertThat(routes).hasSize(225).doesNotHaveDuplicates();
        for (int pass = 0; pass < 2; pass++) {
            String tenant = UUID.randomUUID().toString();
            String branch = UUID.randomUUID().toString();
            String actor = UUID.randomUUID().toString();
            String token = UUID.randomUUID().toString();
            String platform = UUID.randomUUID().toString();
            when(jwtDecoder.decode(token)).thenReturn(Mono.just(Jwt.withTokenValue(token).header("alg", "RS256")
                    .subject(actor).claim("tenant_id", tenant).claim("branch_id", branch).claim("role", "OWNER").build()));
            when(jwtDecoder.decode(platform)).thenReturn(Mono.just(Jwt.withTokenValue(platform).header("alg", "RS256")
                    .subject(actor).claim("role", "SUPER_ADMIN").claim("is_platform_admin", true).build()));
            for (String route : routes) {
                String[] fields = route.split(" ");
                boolean scoped = fields[0].equals("TENANT");
                boolean admin = fields[0].equals("PLATFORM");
                boolean login = fields[0].equals("STAFF_LOGIN");
                String path = fields[2].replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
                String foreign = UUID.randomUUID().toString();
                var request = MockServerHttpRequest.method(HttpMethod.valueOf(fields[1]), path)
                        .header("X-Tenant-Id", foreign).header("X-Branch-Id", foreign)
                        .header("X-User-Id", foreign).header("X-User-Role", "MANAGER");
                if (scoped || admin) {
                    request.header(HttpHeaders.AUTHORIZATION, "Bearer " + (admin ? platform : token));
                }
                var delivered = new AtomicReference<HttpHeaders>();
                filter.filter(MockServerWebExchange.from(request.build()), next -> {
                    delivered.set(next.getRequest().getHeaders());
                    return Mono.empty();
                }).block(Duration.ofSeconds(3));
                var headers = delivered.get();
                assertThat(headers).as(route).isNotNull();
                assertThat(headers.getFirst("X-User-Id")).as(route).isEqualTo(scoped || admin ? actor : null);
                assertThat(headers.getFirst("X-Tenant-Id")).as(route).isEqualTo(scoped ? tenant : login ? foreign : null);
                if (scoped) {
                    assertThat(headers.get("X-Tenant-Id")).as(route).containsExactly(tenant);
                    assertThat(headers.get("X-Branch-Id")).as(route).containsExactly(branch);
                    assertThat(headers.get("X-User-Role")).as(route).containsExactly("OWNER");
                } else if (!login) {
                    assertThat(headers.getFirst("X-Branch-Id")).as(route).isNullOrEmpty();
                }
            }
        }
    }
}
