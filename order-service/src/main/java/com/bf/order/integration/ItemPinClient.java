package com.bf.order.integration;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.OrderFailure;
import com.bf.order.security.OrderScope;

import jakarta.annotation.PreDestroy;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public final class ItemPinClient implements AutoCloseable {
    private final String base;
    private final String secret;
    private final String gateway;
    private final JsonMapper mapper;
    private final HttpClient client =
            HttpClient.newBuilder()
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .connectTimeout(Duration.ofSeconds(3))
                    .build();

    public ItemPinClient(
            @Value("${services.auth.url:}") String base,
            @Value("${order.dependencies.branch.secret:}") String secret,
            @Value("${order.gateway-secret:}") String gateway,
            JsonMapper mapper) {
        this.base = base;
        this.secret = secret;
        this.gateway = gateway;
        this.mapper = mapper;
    }

    @Override
    @PreDestroy
    public void close() {
        client.close();
    }

    public void verify(UUID requestId, UUID deviceId, UUID reviewer, String pin) {
        var scope = OrderScopeContext.require();
        if ((scope.role() != OrderScope.Role.CASHIER && scope.role() != OrderScope.Role.MANAGER)
                || reviewer == null
                || reviewer.equals(scope.userId())
                || requestId == null
                || deviceId == null
                || pin == null
                || !pin.matches("[0-9]{4}")
                || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) {
            throw denied();
        }
        var bearer = attrs.getRequest().getHeader("Authorization");
        if (bearer == null || !bearer.startsWith("Bearer ")) {
            throw denied();
        }
        try {
            var uri = URI.create(base);
            if (secret.isBlank() || secret.equals(gateway)
                    || uri.getHost() == null
                    || uri.getUserInfo() != null
                    || !("https".equals(uri.getScheme())
                            || ("http".equals(uri.getScheme())
                                    && List.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost())))) {
                throw unavailable();
            }
            var body = Map.of("requestId", requestId, "deviceId", deviceId, "approverId", reviewer, "pin", pin);
            var request =
                    HttpRequest.newBuilder(uri.resolve("/internal/order/item-change-pin"))
                            .timeout(Duration.ofSeconds(4))
                            .header("Authorization", bearer)
                            .header("X-Order-Secret", secret)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body)))
                            .build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 401 || response.statusCode() == 403) {
                throw denied();
            }
            if (response.statusCode() != 200) {
                throw unavailable();
            }
            var envelope = mapper.readTree(response.body());
            var result = envelope.path("data");
            if (!envelope.path("success").asBoolean()
                    || !scope.tenantId().toString().equals(result.path("tenantId").asText())
                    || !scope.branchId().toString().equals(result.path("branchId").asText())
                    || !scope.userId().toString().equals(result.path("requesterId").asText())
                    || !requestId.toString().equals(result.path("requestId").asText())
                    || !deviceId.toString().equals(result.path("deviceId").asText())
                    || !reviewer.toString().equals(result.path("approverId").asText())) {
                throw denied();
            }
            switch (result.path("decision").asText()) {
                case "ITEM_CHANGE_VERIFIED" -> {
                    return;
                }
                case "LOCKED" -> throw new OrderFailure(429, "ITEM_PIN_LOCKED");
                default -> throw denied();
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | JacksonException | IllegalArgumentException error) {
            throw unavailable();
        }
    }

    private OrderFailure denied() {
        return new OrderFailure(403, "ITEM_APPROVAL_DENIED");
    }

    private OrderFailure unavailable() {
        return new OrderFailure(503, "ITEM_APPROVAL_UNAVAILABLE");
    }
}
