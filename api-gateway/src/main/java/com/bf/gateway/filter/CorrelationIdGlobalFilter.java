package com.bf.gateway.filter;

import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.util.UUID;

@Slf4j
@Component
public class CorrelationIdGlobalFilter implements GlobalFilter, Ordered {

    public static final String CORRELATION_ID_HEADER = "X-Request-Id";
    public static final String CORRELATION_ID_ALIAS = "X-Correlation-Id";
    public static final String START_TIME_ATTR = "GATEWAY_START_TIME";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();

        // 1. Trích xuất hoặc sinh mới Request ID
        String correlationId = request.getHeaders().getFirst(CORRELATION_ID_HEADER);
        if (correlationId == null || correlationId.isBlank()) {
            correlationId = request.getHeaders().getFirst(CORRELATION_ID_ALIAS);
        }
        if (correlationId == null || correlationId.isBlank()) {
            correlationId = UUID.randomUUID().toString();
        }

        final String finalCorrelationId = correlationId;

        // 2. Gắn X-Request-Id vào Request gửi sang downstream microservice
        ServerHttpRequest mutatedRequest = request.mutate()
                .header(CORRELATION_ID_HEADER, finalCorrelationId)
                .build();

        // 3. Gắn X-Request-Id vào Response header trả về cho Client
        ServerHttpResponse response = exchange.getResponse();
        response.getHeaders().set(CORRELATION_ID_HEADER, finalCorrelationId);

        // 4. Lưu thời điểm bắt đầu để đo Latency
        exchange.getAttributes().put(START_TIME_ATTR, System.currentTimeMillis());

        ServerWebExchange mutatedExchange = exchange.mutate()
                .request(mutatedRequest)
                .build();

        // 5. Post-Filter: Ghi log truy vết sau khi hoàn tất request
        return chain.filter(mutatedExchange)
                .doFinally(signalType -> {
                    Long startTime = mutatedExchange.getAttribute(START_TIME_ATTR);
                    long duration = startTime != null ? System.currentTimeMillis() - startTime : 0;
                    Integer statusCode = response.getStatusCode() != null ? response.getStatusCode().value() : 500;
                    if (statusCode == 403 || statusCode == 404) {
                        // A missing resource and a hidden foreign ID must remain indistinguishable.
                        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
                        log.warn("event=resource_access_denied_or_missing request={} route={} method={} status={}",
                                request.getId(), route == null ? "unknown" : route.getId(),
                                request.getMethod(), statusCode);
                        return;
                    }
                    String clientIp = resolveClientIp(mutatedRequest);

                    log.info("[ACCESS LOG] ID={} | Method={} | Path={} | Status={} | Latency={}ms | ClientIP={}",
                            finalCorrelationId,
                            mutatedRequest.getMethod(),
                            mutatedRequest.getURI().getPath(),
                            statusCode,
                            duration,
                            clientIp);
                });
    }

    private String resolveClientIp(ServerHttpRequest request) {
        String xForwardedFor = request.getHeaders().getFirst("X-Forwarded-For");
        if (xForwardedFor != null && !xForwardedFor.isBlank()) {
            return xForwardedFor.split(",")[0].trim();
        }
        InetSocketAddress remoteAddress = request.getRemoteAddress();
        if (remoteAddress != null && remoteAddress.getAddress() != null) {
            return remoteAddress.getAddress().getHostAddress();
        }
        return "unknown";
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}

