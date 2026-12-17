package com.bf.gateway.filter;

import org.junit.jupiter.api.Test;
import com.bf.gateway.security.AccessVerificationClient;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import java.util.List;
import static org.mockito.Mockito.mock;

class GuestEntryFilterTest {
    @Test
    void guestPostRemovesStaffClaimsAndKeepsAcceptanceProtected() {
        var filter = new JwtAuthGlobalFilter(mock(AccessVerificationClient.class), mock(ReactiveJwtDecoder.class),
                mock(ReactiveStringRedisTemplate.class));
        ReflectionTestUtils.setField(filter, "authEnabled", true);
        ReflectionTestUtils.setField(filter, "internalSecretKey", "test-internal-secret");
        var chain = mock(GatewayFilterChain.class);
        var guest = MockServerHttpRequest.post("/api/v1/orders/guest-entry")
                .header("Authorization", "Bearer ignored")
                .header("Cookie", "session=ignored")
                .header("X-Tenant-Id", "ignored")
                .header("X-Branch-Id", "ignored")
                .header("X-User-Id", "ignored")
                .header("X-Internal-Secret", "ignored").build();
        StepVerifier.create(filter.filter(MockServerWebExchange.from(guest), forwarded -> {
            var headers = forwarded.getRequest().getHeaders();
            assertThat(headers.getFirst("X-Internal-Secret")).isEqualTo("test-internal-secret");
            for (String name : List.of("Authorization", "Cookie", "X-Tenant-Id", "X-Branch-Id", "X-User-Id")) {
                assertThat(headers.getFirst(name)).isNull();
            }
            return Mono.empty();
        })).verifyComplete();
        var accept = MockServerWebExchange.from(MockServerHttpRequest.post("/api/v1/orders/guest-tables/1/accept"));
        StepVerifier.create(filter.filter(accept, chain)).verifyComplete();
        assertThat(accept.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(chain, never()).filter(any());
    }
}
