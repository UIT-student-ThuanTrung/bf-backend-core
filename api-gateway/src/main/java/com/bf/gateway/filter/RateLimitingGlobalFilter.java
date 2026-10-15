package com.bf.gateway.filter;

import com.bf.gateway.filter.dto.ErrorResponse;
import com.bf.gateway.ratelimit.RedisTokenBucketRateLimiter;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;

@Slf4j
@Component
@RequiredArgsConstructor
public class RateLimitingGlobalFilter implements GlobalFilter, Ordered {

    public static final String HEADER_REMAINING = "X-RateLimit-Remaining";
    public static final String HEADER_REPLENISH_RATE = "X-RateLimit-Replenish-Rate";
    public static final String HEADER_BURST_CAPACITY = "X-RateLimit-Burst-Capacity";
    public static final String HEADER_RETRY_AFTER = "Retry-After";

    private final RedisTokenBucketRateLimiter rateLimiter;
    private final KeyResolver ipKeyResolver;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getURI().getPath();

        // Chỉ áp dụng giới hạn Rate Limiting cho các route API nghiệp vụ (/api/**)
        // Bỏ qua các endpoint Swagger UI, docs và tài nguyên tĩnh
        if (!path.startsWith("/api/")) {
            return chain.filter(exchange);
        }

        return ipKeyResolver.resolve(exchange)
                .defaultIfEmpty("127.0.0.1")
                .flatMap(key -> rateLimiter.isAllowed(key)
                        .flatMap(result -> {
                            ServerHttpResponse response = exchange.getResponse();

                            // Đính kèm các header Rate Limiting tiêu chuẩn
                            response.getHeaders().set(HEADER_REPLENISH_RATE, String.valueOf(result.replenishRate()));
                            response.getHeaders().set(HEADER_BURST_CAPACITY, String.valueOf(result.burstCapacity()));
                            response.getHeaders().set(HEADER_REMAINING, String.valueOf(result.tokensRemaining()));

                            if (result.isAllowed()) {
                                return chain.filter(exchange);
                            }

                            // Chặn khi vượt quá quota (HTTP 429 Too Many Requests)
                            log.warn("[RATE LIMIT BLOCKED] Key: {} exceeded rate limit on path: {}", key, path);
                            response.getHeaders().set(HEADER_RETRY_AFTER, "1");
                            return writeRateLimitExceededResponse(exchange, path);
                        }));
    }

    private Mono<Void> writeRateLimitExceededResponse(ServerWebExchange exchange, String path) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        ErrorResponse errorResponse = ErrorResponse.of(
                HttpStatus.TOO_MANY_REQUESTS.value(),
                HttpStatus.TOO_MANY_REQUESTS.getReasonPhrase(),
                "Rate limit exceeded. Maximum allowable request capacity reached. Please retry later.",
                path
        );

        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(errorResponse);
        } catch (JsonProcessingException e) {
            bytes = "{\"status\":429,\"error\":\"Too Many Requests\",\"message\":\"Rate limit exceeded\"}".getBytes(StandardCharsets.UTF_8);
        }

        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 2;
    }
}

