package com.bf.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.bf.gateway.security.AccessVerificationClient;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class OwnerMfaGatewayAdmissionTest {
    private static final String BASE = "/api/v1/auth/owner-mfa/";

    private final JwtAuthGlobalFilter filter = new JwtAuthGlobalFilter(
            mock(AccessVerificationClient.class),
            mock(ReactiveJwtDecoder.class),
            mock(ReactiveStringRedisTemplate.class));

    @ParameterizedTest
    @ValueSource(strings = {"login", "verify", "recovery", "re-enrollment", "re-enrollment/confirm"})
    void admitsOnlyPostForEachPreAuthRouteAndStripsIdentityHeaders(String path) {
        ReflectionTestUtils.setField(filter, "authEnabled", true);
        var post = MockServerWebExchange.from(MockServerHttpRequest.post(BASE + path)
                .header(JwtAuthGlobalFilter.HEADER_USER_ID, "client-provided")
                .header(JwtAuthGlobalFilter.HEADER_TENANT_ID, "client-provided")
                .header(JwtAuthGlobalFilter.HEADER_INTERNAL_SECRET, "client-provided"));
        GatewayFilterChain expectForward = exchange -> {
            var headers = exchange.getRequest().getHeaders();
            assertThat(headers.getFirst(JwtAuthGlobalFilter.HEADER_USER_ID)).isNull();
            assertThat(headers.getFirst(JwtAuthGlobalFilter.HEADER_TENANT_ID)).isNull();
            assertThat(headers.getFirst(JwtAuthGlobalFilter.HEADER_INTERNAL_SECRET)).isNull();
            exchange.getResponse().setStatusCode(HttpStatus.NO_CONTENT);
            return Mono.empty();
        };
        StepVerifier.create(filter.filter(post, expectForward)).verifyComplete();
        assertThat(post.getResponse().getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        var get = MockServerWebExchange.from(MockServerHttpRequest.get(BASE + path));
        StepVerifier.create(filter.filter(get, expectForward)).verifyComplete();
        assertThat(get.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"enrollment", "enrollment/confirm", "verify/extra"})
    void doesNotAdmitOtherOwnerMfaPathsWithoutBearerToken(String path) {
        ReflectionTestUtils.setField(filter, "authEnabled", true);
        var post = MockServerWebExchange.from(MockServerHttpRequest.post(BASE + path));
        GatewayFilterChain expectRejection = exchange -> Mono.error(new AssertionError("Unexpected downstream request"));
        StepVerifier.create(filter.filter(post, expectRejection)).verifyComplete();
        assertThat(post.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}
