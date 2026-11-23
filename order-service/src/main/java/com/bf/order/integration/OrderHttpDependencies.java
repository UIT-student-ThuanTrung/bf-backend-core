package com.bf.order.integration;

import com.bf.order.api.OrderApi.ItemInput;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;
import com.bf.order.domain.RecipeReferenceSet;
import com.bf.order.domain.TakeawayPolicy;
import com.bf.order.security.OrderDownstreamHeaders;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import jakarta.annotation.PreDestroy;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Disabled until each owner accepts the integration contract; no fallback values or ACKs. */
@Component
public class OrderHttpDependencies implements OrderDependencies, AutoCloseable {
    private final Environment environment;
    private final OrderDownstreamHeaders headers;
    private final JsonMapper json;
    private final HttpClient client;

    public OrderHttpDependencies(
            Environment environment,
            OrderDownstreamHeaders headers,
            JsonMapper json,
            @Value("${order.dependencies.timeout-ms:3000}") int timeoutMs) {
        this.environment = environment;
        this.headers = headers;
        this.json = json;
        if (timeoutMs < 1 || timeoutMs > 30000)
            throw new IllegalArgumentException("Invalid dependency timeout");
        client =
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofMillis(timeoutMs))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
    }

    @Override
    public Order.OpenShift verifyShift(UUID id) {
        var shift = call("cashflow", "verify-shift", Map.of("shiftId", id), ShiftAuthority.class);
        return new Order.OpenShift(
                shift.shiftId(), shift.tenantId(), shift.branchId(), shift.status());
    }

    // Cashflow's published ShiftView also includes opening/closing/accounting metadata.
    // Ignore additive owner metadata at this boundary, not unknown fields in public Order requests.
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ShiftAuthority(UUID shiftId, UUID tenantId, UUID branchId, String status) {}

    @Override
    public TakeawayPolicy takeawayPolicy() {
        var policy = call("branch", "takeaway-policy", Map.of(), TakeawayPolicy.class);
        var scope = OrderScopeContext.require();
        policy.requireScope(scope.tenantId(), scope.branchId(), Instant.now());
        return policy;
    }

    @Override
    public void verifyTable(UUID id) {
        var table = call("table", "verify-table", Map.of("tableId", id), TableAuthority.class);
        var scope = OrderScopeContext.require();
        if (!id.equals(table.tableId())
                || !scope.tenantId().equals(table.tenantId())
                || !scope.branchId().equals(table.branchId())
                || !table.active()) throw new OrderFailure(404, "RESOURCE_NOT_FOUND");
        if (!"AVAILABLE".equals(table.status())) throw OrderFailure.conflict("TABLE_NOT_AVAILABLE");
    }

    public record TableAuthority(
            UUID tableId, UUID tenantId, UUID branchId, boolean active, String status) {}

    @Override
    public Order.Quote quote(ItemInput input) {
        var quote = call("catalog", "sales-quote", input, Order.Quote.class);
        if (!input.variantId().equals(quote.variantId())
                || input.optionItemIds().size() != quote.options().size()
                || !new HashSet<>(input.optionItemIds())
                        .equals(
                                quote.options().stream()
                                        .map(Order.Option::optionItemId)
                                        .collect(Collectors.toSet())))
            throw new OrderFailure(503, "INVALID_CATALOG_QUOTE");
        return quote;
    }

    @Override
    public RecipeReferenceSet references(Order.Item item) {
        var refs =
                call(
                        "recipe",
                        "reference-set",
                        Map.of(
                                "variantId",
                                item.quote().variantId(),
                                "optionItemIds",
                                item.quote().options().stream()
                                        .map(Order.Option::optionItemId)
                                        .toList()),
                        RecipeReferenceSet.class);
        refs.requireVariant(item.quote().variantId());
        return refs;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RoutedItem(UUID orderItemId) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RoutedGroup(UUID prepAreaId, List<RoutedItem> items) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RouteItemsResponse(List<RoutedGroup> groups) {}

    @Override
    public Map<UUID, UUID> resolvePrepAreas(List<Order.Item> items) {
        if (items == null || items.isEmpty()) return Map.of();
        String endpoint = environment.getProperty("order.dependencies.kitchen.route-items-url", "");
        String secret = environment.getProperty("order.dependencies.kitchen.secret", "");
        if (endpoint.isBlank() || secret.isBlank()) {
            return Map.of();
        }
        List<Map<String, Object>> payloadItems = new java.util.ArrayList<>();
        for (var item : items) {
            UUID prodId = item.quote().productId();
            if (prodId == null) {
                prodId = item.quote().variantId();
            }
            if (prodId == null) continue;
            var entry = new HashMap<String, Object>();
            entry.put("orderItemId", item.orderItemId());
            entry.put("productId", prodId);
            if (item.quote().categoryId() != null) {
                entry.put("categoryId", item.quote().categoryId());
            }
            entry.put(
                    "productName",
                    item.quote().productName() != null
                            ? item.quote().productName()
                            : "Item-" + item.orderItemId().toString().substring(0, 8));
            entry.put("quantity", item.quantity());
            if (item.note() != null) {
                entry.put("note", item.note());
            }
            payloadItems.add(entry);
        }
        if (payloadItems.isEmpty()) {
            return Map.of();
        }
        var routed =
                call(
                        "kitchen",
                        "route-items",
                        Map.of("items", payloadItems),
                        RouteItemsResponse.class);
        Map<UUID, UUID> resolved = new HashMap<>();
        if (routed != null && routed.groups() != null) {
            for (var group : routed.groups()) {
                if (group.prepAreaId() == null || group.items() == null) continue;
                for (var item : group.items()) {
                    if (item.orderItemId() != null) {
                        resolved.put(item.orderItemId(), group.prepAreaId());
                    }
                }
            }
        }
        return resolved;
    }

    public record DurableAck(UUID eventId, boolean durable) {}

    @Override
    public void deliver(String target, String storedPayload) {
        var payload = json.readTree(storedPayload);
        UUID eventId = UUID.fromString(payload.path("eventId").asText());
        if ("CASHFLOW".equals(target)) {
            var ack = call("cashflow", "receive", payload, DurableAck.class);
            if (!ack.durable() || !eventId.equals(ack.eventId()))
                throw new OrderFailure(503, "DURABLE_ACK_REQUIRED");
            return;
        }
        String action;
        if ("KITCHEN".equals(target)) {
            String kitchenAction = payload.path("action").asText();
            if ("ITEM_CANCELLED".equals(kitchenAction)) {
                action = "cancel-item";
            } else if ("ITEM_MODIFIED".equals(kitchenAction)) {
                action = "modify-item";
            } else if ("TABLE_MOVED".equals(kitchenAction)) {
                action = "move-table";
            } else if ("TAKEAWAY".equals(payload.path("orderType").asText())) {
                action = "receive-takeaway";
            } else {
                action = "receive";
            }
        } else {
            action = "receive";
        }
        var ack = call(target.toLowerCase(Locale.ROOT), action, payload, DurableAck.class);
        if (!ack.durable() || !eventId.equals(ack.eventId()))
            throw new OrderFailure(503, "DURABLE_ACK_REQUIRED");
    }

    private <T> T call(String owner, String action, Object body, Class<T> type) {
        String prefix = "order.dependencies." + owner;
        String endpoint = environment.getProperty(prefix + "." + action + "-url", "");
        String secret = environment.getProperty(prefix + ".secret", "");
        if (endpoint.isBlank() || secret.isBlank())
            throw new OrderFailure(503, "DEPENDENCY_NOT_CONFIGURED");
        URI uri;
        try {
            uri = URI.create(endpoint);
            if ((!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme()))
                    || uri.getHost() == null
                    || uri.getUserInfo() != null
                    || uri.getFragment() != null) throw new IllegalArgumentException();
        } catch (IllegalArgumentException ex) {
            throw new OrderFailure(503, "DEPENDENCY_CONFIGURATION_INVALID");
        }
        var request =
                HttpRequest.newBuilder(uri)
                        .timeout(
                                Duration.ofMillis(
                                        environment.getProperty(
                                                "order.dependencies.timeout-ms",
                                                Integer.class,
                                                3000)))
                        .header("Content-Type", "application/json");
        try {
            var outgoing = headers.forTarget(secret);
            // Cashflow authenticates a service credential and explicit scope at its ingress.
            // Its shared servlet filter interprets X-User-Id as a Gateway impersonation
            // attempt. No Cashflow owner operation consumes an Order user's identity.
            if ("cashflow".equals(owner)) outgoing.remove("X-User-Id");
            outgoing.forEach(
                    (name, values) -> values.forEach(value -> request.header(name, value)));
        } catch (IllegalArgumentException ex) {
            throw new OrderFailure(503, "DEPENDENCY_CONFIGURATION_INVALID");
        }
        try {
            var response =
                    client.send(
                            request.POST(
                                            HttpRequest.BodyPublishers.ofString(
                                                    json.writeValueAsString(body)))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300)
                throw new OrderFailure(503, "DEPENDENCY_REJECTED_REQUEST");
            var envelope = json.readTree(response.body());
            if (!envelope.path("success").asBoolean()
                    || envelope.path("data").isMissingNode()
                    || envelope.path("data").isNull())
                throw new OrderFailure(503, "DEPENDENCY_INVALID_RESPONSE");
            return json.treeToValue(envelope.path("data"), type);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new OrderFailure(503, "DEPENDENCY_INTERRUPTED");
        } catch (IOException | JacksonException ex) {
            throw new OrderFailure(503, "DEPENDENCY_UNAVAILABLE");
        }
    }

    @PreDestroy
    @Override
    public void close() {
        client.close();
    }
}
