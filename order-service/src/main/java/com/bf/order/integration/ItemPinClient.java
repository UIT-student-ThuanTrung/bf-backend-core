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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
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
        verifyPin(requestId, deviceId, reviewer, pin, null);
    }

    public record RefundApproval(
            UUID requestId, UUID deviceId, UUID approverId, String fingerprint, Instant issuedAt) {}

    public RefundApproval verifyRefund(UUID deviceId, UUID orderId, int version, String fingerprint, String pin) {
        var scope = OrderScopeContext.require();
        if (scope.role() != OrderScope.Role.MANAGER || deviceId == null || !pin.matches("[0-9]{4}")) {
            throw new OrderFailure(403, "REFUND_OWNER_REQUIRED");
        }
        var requestId = UUID.randomUUID();
        try {
            var result = call("/internal/order/refund-pin", bearer(), Map.of(
                    "requestId", requestId, "deviceId", deviceId, "orderId", orderId,
                    "version", version, "fingerprint", fingerprint, "pin", pin));
            requireBinding(result, scope, requestId, deviceId);
            if ("LOCKED".equals(result.path("decision").asText())) {
                throw new OrderFailure(429, "REFUND_PIN_LOCKED");
            }
            UUID owner = UUID.fromString(result.path("approverId").asText());
            if (owner.equals(scope.userId()) || !"REFUND_VERIFIED".equals(result.path("decision").asText())
                    || !orderId.toString().equals(result.path("orderId").asText())
                    || version != result.path("version").asInt()
                    || !fingerprint.equals(result.path("fingerprint").asText())) {
                throw new OrderFailure(403, "REFUND_PIN_DENIED");
            }
            return new RefundApproval(requestId, deviceId, owner, fingerprint,
                    Instant.parse(result.path("issuedAt").asText()));
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | JacksonException | IllegalArgumentException | DateTimeParseException error) {
            throw unavailable();
        }
    }

    public record DiscountBinding(UUID orderId, int version, String fingerprint) {}

    public Instant verifyDiscount(UUID requestId, UUID deviceId, UUID reviewer, String pin, DiscountBinding binding) {
        return verifyPin(requestId, deviceId, reviewer, pin, binding);
    }

    public record DiscountApprover(UUID approverId, String displayName) {}

    public List<DiscountApprover> discountApprovers(UUID deviceId) {
        var scope = OrderScopeContext.require();
        if ((scope.role() != OrderScope.Role.CASHIER && scope.role() != OrderScope.Role.MANAGER)
                || deviceId == null) {
            throw denied();
        }
        UUID requestId = UUID.randomUUID();
        String bearer = bearer();
        try {
            var result = call("/internal/order/discount-approvers", bearer,
                    Map.of("deviceId", deviceId, "requestId", requestId));
            requireBinding(result, scope, requestId, deviceId);
            var candidates = result.path("approvers");
            if (!candidates.isArray() || candidates.size() > 100) {
                throw unavailable();
            }
            var approvers = new ArrayList<DiscountApprover>();
            for (var candidate : candidates) {
                UUID approver = OrderScope.uuid(candidate.path("approverId").asText());
                String name = candidate.path("displayName").asText();
                if (approver.equals(scope.userId()) || name.isBlank() || name.length() > 100) {
                    throw denied();
                }
                approvers.add(new DiscountApprover(approver, name));
            }
            return List.copyOf(approvers);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | JacksonException | IllegalArgumentException error) {
            throw unavailable();
        }
    }

    private Instant verifyPin(UUID requestId, UUID deviceId, UUID reviewer, String pin, DiscountBinding discount) {
        var scope = OrderScopeContext.require();
        if ((scope.role() != OrderScope.Role.CASHIER && scope.role() != OrderScope.Role.MANAGER)
                || reviewer == null
                || reviewer.equals(scope.userId())
                || requestId == null
                || deviceId == null
                || pin == null
                || !pin.matches("[0-9]{4}")) {
            throw denied();
        }
        String bearer = bearer();
        try {
            Map<String, Object> body = new HashMap<>(Map.of(
                    "requestId", requestId, "deviceId", deviceId, "approverId", reviewer, "pin", pin));
            if (discount != null) {
                body.put("orderId", discount.orderId());
                body.put("version", discount.version());
                body.put("fingerprint", discount.fingerprint());
            }
            String path = discount == null ? "/internal/order/item-change-pin" : "/internal/order/discount-pin";
            var result = call(path, bearer, body);
            requireBinding(result, scope, requestId, deviceId);
            if (!reviewer.toString().equals(result.path("approverId").asText())) {
                throw denied();
            }
            String decision = result.path("decision").asText();
            if ("LOCKED".equals(decision)) {
                throw new OrderFailure(429, discount == null ? "ITEM_PIN_LOCKED" : "DISCOUNT_PIN_LOCKED");
            }
            if (discount == null && "ITEM_CHANGE_VERIFIED".equals(decision)) {
                return null;
            }
            if (discount != null && "DISCOUNT_VERIFIED".equals(decision)
                    && discount.orderId().toString().equals(result.path("orderId").asText())
                    && discount.version() == result.path("version").asInt()
                    && discount.fingerprint().equals(result.path("fingerprint").asText())) {
                try {
                    return Instant.parse(result.path("issuedAt").asText());
                } catch (DateTimeParseException invalid) {
                    throw unavailable();
                }
            }
            throw denied();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | JacksonException | IllegalArgumentException error) {
            throw unavailable();
        }
    }

    private String bearer() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            throw denied();
        }
        var bearer = attributes.getRequest().getHeader("Authorization");
        if (bearer == null || !bearer.startsWith("Bearer ")) {
            throw denied();
        }
        return bearer;
    }

    private JsonNode call(String path, String bearer, Map<String, Object> body)
            throws IOException, InterruptedException {
        var uri = URI.create(base);
        if (secret.isBlank() || secret.equals(gateway)
                || uri.getHost() == null
                || uri.getUserInfo() != null
                || !("https".equals(uri.getScheme())
                        || ("http".equals(uri.getScheme())
                                && List.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost())))) {
            throw unavailable();
        }
        var request = HttpRequest.newBuilder(uri.resolve(path))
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
        if (!envelope.path("success").asBoolean()) {
            throw denied();
        }
        return envelope.path("data");
    }

    private void requireBinding(JsonNode result, OrderScope scope, UUID requestId, UUID deviceId) {
        if (!scope.tenantId().toString().equals(result.path("tenantId").asText())
                || !scope.branchId().toString().equals(result.path("branchId").asText())
                || !scope.userId().toString().equals(result.path("requesterId").asText())
                || !requestId.toString().equals(result.path("requestId").asText())
                || !deviceId.toString().equals(result.path("deviceId").asText())) {
            throw denied();
        }
    }

    private OrderFailure denied() {
        return new OrderFailure(403, "ITEM_APPROVAL_DENIED");
    }

    private OrderFailure unavailable() {
        return new OrderFailure(503, "ITEM_APPROVAL_UNAVAILABLE");
    }
}
