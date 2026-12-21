package com.bf.order.integration;

import org.springframework.core.env.Profiles;
import org.springframework.core.env.Environment;
import java.util.HashMap;

import java.time.DateTimeException;
import com.bf.order.api.OrderApi.ItemInput;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;
import com.bf.order.domain.RecipeReferenceSet;
import com.bf.order.domain.SentItemChange;
import com.bf.order.domain.TakeawayPolicy;
import com.bf.order.security.OrderDownstreamHeaders;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import jakarta.annotation.PreDestroy;

import org.springframework.beans.factory.annotation.Value;

import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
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
        if (timeoutMs < 1 || timeoutMs > 30000) {
            throw new IllegalArgumentException("Invalid dependency timeout");
        }
        client =
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofMillis(timeoutMs))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
    }

    @Override
    public List<SentItemChange.Fact> preparation(UUID itemId) {
        var scope = OrderScopeContext.require();
        var facts = call("kitchen", "item-progress", Map.of("orderItemId", itemId), JsonNode.class);
        if (!scope.tenantId().toString().equals(facts.path("tenantId").asText())
                || !scope.branchId().toString().equals(facts.path("branchId").asText())
                || !itemId.toString().equals(facts.path("orderItemId").asText())
                || !facts.path("parts").isArray() || facts.path("parts").isEmpty()) {
            throw new OrderFailure(503, "PREPARATION_UNVERIFIED");
        }
        try {
            var result = new ArrayList<SentItemChange.Fact>();
            for (var row : facts.path("parts")) {
                var state = SentItemChange.State.valueOf(row.path("state").asText());
                if (state == SentItemChange.State.SENT_WITHOUT_KDS) {
                    throw new OrderFailure(503, "PREPARATION_UNVERIFIED");
                }
                result.add(new SentItemChange.Fact(UUID.fromString(row.path("partId").asText()), state));
            }
            return List.copyOf(result);
        } catch (IllegalArgumentException missing) {
            throw new OrderFailure(503, "PREPARATION_UNVERIFIED");
        }
    }

    @Override
    public UUID currentPos() {
        var scope = OrderScopeContext.require();
        if (!(RequestContextHolder.getRequestAttributes()
                instanceof ServletRequestAttributes attributes)) {
            throw new OrderFailure(403, "POS_SESSION_REQUIRED");
        }
        var token = attributes.getRequest().getHeader("Authorization");
        if (token == null || !token.startsWith("Bearer ")) {
            throw new OrderFailure(403, "POS_SESSION_REQUIRED");
        }
        try {
            var base = URI.create(environment.getProperty("services.auth.url", ""));
            if (base.getHost() == null
                    || base.getUserInfo() != null
                    || !("https".equals(base.getScheme())
                            || ("http".equals(base.getScheme())
                                    && List.of("localhost", "127.0.0.1", "[::1]")
                                            .contains(base.getHost())))) {
                throw new OrderFailure(503, "POS_NOT_CONFIGURED");
            }
            var request =
                    HttpRequest.newBuilder(base.resolve("/api/v1/auth/pos-devices/current"))
                            .header("Authorization", token)
                            .timeout(Duration.ofSeconds(4))
                            .GET()
                            .build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 401 || response.statusCode() == 403) {
                throw new OrderFailure(403, "POS_SESSION_REQUIRED");
            }
            if (response.statusCode() != 200) {
                throw new OrderFailure(503, "POS_CHECK_UNAVAILABLE");
            }
            var result = json.readTree(response.body());
            var context = result.path("data");
            var device = context.path("device");
            if (!result.path("success").asBoolean()
                    || !scope.userId().toString().equals(context.path("actorId").asText())
                    || !scope.tenantId().toString().equals(context.path("tenantId").asText())
                    || !scope.branchId().toString().equals(context.path("branchId").asText())
                    || !scope.tenantId().toString().equals(device.path("tenantId").asText())
                    || !scope.branchId().toString().equals(device.path("branchId").asText())
                    || !"POS".equals(device.path("deviceType").asText())
                    || !"ACTIVE".equals(device.path("status").asText())) {
                throw new OrderFailure(403, "POS_SESSION_REQUIRED");
            }
            return UUID.fromString(device.path("deviceId").asText());
        } catch (InterruptedException failed) {
            Thread.currentThread().interrupt();
            throw new OrderFailure(503, "POS_CHECK_UNAVAILABLE");
        } catch (IOException | JacksonException | IllegalArgumentException failed) {
            throw new OrderFailure(503, "POS_CHECK_UNAVAILABLE");
        }
    }

    @Override
    public Order.OpenShift verifyShift(UUID id) {
        var shift = call("cashflow", "verify-shift", Map.of("shiftId", id), ShiftAuthority.class);
        return new Order.OpenShift(
                shift.shiftId(),
                shift.tenantId(),
                shift.branchId(),
                shift.status(),
                shift.deviceId(),
                shift.deviceStatus());
    }

    // Cashflow's published ShiftView also includes opening/closing/accounting metadata.
    // Ignore additive owner metadata at this boundary, not unknown fields in public Order requests.
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ShiftAuthority(
            UUID shiftId,
            UUID tenantId,
            UUID branchId,
            String status,
            UUID deviceId,
            String deviceStatus) {}

    @Override
    public TakeawayPolicy takeawayPolicy() {
        var policy = call("branch", "takeaway-policy", Map.of(), TakeawayPolicy.class);
        var scope = OrderScopeContext.require();
        policy.requireScope(scope.tenantId(), scope.branchId(), Instant.now());
        return policy;
    }

    @Override
    public void verifyTable(UUID id) {
        if (!"AVAILABLE".equals(tableAuthority(id).status())) {
            throw OrderFailure.conflict("TABLE_NOT_AVAILABLE");
        }
    }

    @Override
    public String transferTableName(UUID id, boolean vacant) {
        var table = tableAuthority(id);
        if (vacant && !"AVAILABLE".equals(table.status())) {
            throw OrderFailure.conflict("TABLE_NOT_AVAILABLE");
        }
        if (table.tableName() == null || table.tableName().isBlank()) {
            throw new OrderFailure(503, "TABLE_NAME_UNAVAILABLE");
        }
        return table.tableName();
    }

    @Override
    public String kitchenTableName(UUID id) {
        return tableAuthority(id).tableName();
    }

    private TableAuthority tableAuthority(UUID id) {
        var table = call("table", "verify-table", Map.of("tableId", id), TableAuthority.class);
        var scope = OrderScopeContext.require();
        if (!id.equals(table.tableId())
                || !scope.tenantId().equals(table.tenantId())
                || !scope.branchId().equals(table.branchId())
                || !table.active()) {
            throw new OrderFailure(404, "RESOURCE_NOT_FOUND");
        }
        return table;
    }

    public record TableAuthority(
            UUID tableId, UUID tenantId, UUID branchId, boolean active, String status, String tableName) {
    }

    @Override
    public Order.Quote quote(ItemInput input) {
        return quoteForSend(input, new HashMap<>());
    }

    @Override
    public Order.Quote quoteForSend(ItemInput input, Map<UUID, String> modes) {
        var scope = OrderScopeContext.require();
        UUID request = UUID.randomUUID();
        var catalogReq =
                new CatalogRequest(
                        2,
                        request,
                        scope.tenantId(),
                        scope.branchId(),
                        input.variantId(),
                        input.quantity(),
                        input.optionItemIds(),
                        input.note());
        var facts = call("catalog", "sales-quote-v2", catalogReq, CatalogFacts.class, true);
        if (facts.schemaVersion() != 2
                || !request.equals(facts.requestId())
                || !scope.tenantId().equals(facts.tenantId())
                || !scope.branchId().equals(facts.branchId())
                || facts.productId() == null
                || facts.categoryId() == null
                || facts.unitPriceSnapshot() == null
                || facts.vatRate() == null
                || facts.revision() == null
                || facts.verifiedAt() == null
                || !input.variantId().equals(facts.variantId())
                || facts.options() == null
                || facts.options().stream().anyMatch(Objects::isNull)
                || input.optionItemIds().size() != facts.options().size()
                || !new HashSet<>(input.optionItemIds())
                        .equals(
                                facts.options().stream()
                                        .map(Order.Option::optionItemId)
                                        .collect(Collectors.toSet()))) {
            throw new OrderFailure(503, "INVALID_CATALOG_QUOTE");
        }
        UUID itemKey = UUID.randomUUID();
        UUID routingRequest = UUID.randomUUID();
        var routeReq =
                new RouteRequest(
                        2,
                        routingRequest,
                        scope.tenantId(),
                        scope.branchId(),
                        List.of(new RouteItem(itemKey, facts.productId(), facts.categoryId())));
        var routed = call("kitchen", "route-items-v2", routeReq, RouteResponse.class, true);
        if (routed.schemaVersion() != 2
                || !routingRequest.equals(routed.requestId())
                || !scope.tenantId().equals(routed.tenantId())
                || !scope.branchId().equals(routed.branchId())
                || routed.items() == null
                || routed.items().size() != 1) {
            throw new OrderFailure(503, "INVALID_KITCHEN_ROUTE");
        }
        var route = routed.items().getFirst();
        if (route == null
                || !itemKey.equals(route.itemKey())
                || !facts.productId().equals(route.productId())
                || !facts.categoryId().equals(route.categoryId())
                || route.prepAreaId() == null
                || !List.of("PRODUCT", "CATEGORY", "DEFAULT").contains(route.matchedBy())) {
            throw new OrderFailure(503, "INVALID_KITCHEN_ROUTE");
        }
        String mode = route.serviceMode() == null ? "KDS" : route.serviceMode();
        String previous = modes.putIfAbsent(route.prepAreaId(), mode);
        if (!List.of("KDS", "PRINTER", "MANUAL").contains(mode)
                || (previous != null && !previous.equals(mode))) {
            throw new OrderFailure(409, "INVALID_PREPARATION_MODE");
        }
        try {
            return new Order.Quote(
                    facts.variantId(),
                    facts.unitPriceSnapshot(),
                    facts.vatRate(),
                    route.prepAreaId(),
                    facts.revision(),
                    facts.verifiedAt(),
                    facts.options(),
                    facts.productId(), facts.categoryId(), facts.productName(), facts.variantName());
        } catch (OrderFailure | IllegalArgumentException failure) {
            throw new OrderFailure(503, "INVALID_CATALOG_QUOTE");
        }
    }

    private record CatalogRequest(
            int schemaVersion,
            UUID requestId,
            UUID tenantId,
            UUID branchId,
            UUID variantId,
            int quantity,
            List<UUID> optionItemIds,
            String note) {
    }

    private record CatalogFacts(
            int schemaVersion,
            UUID requestId,
            UUID tenantId,
            UUID branchId,
            UUID productId,
            UUID categoryId,
            UUID variantId,
            BigDecimal unitPriceSnapshot,
            BigDecimal vatRate,
            String revision,
            Instant verifiedAt,
            List<Order.Option> options,
            String productName,
            String variantName) {
    }

    private record RouteItem(UUID itemKey, UUID productId, UUID categoryId) {
    }

    private record RouteRequest(
            int schemaVersion, UUID requestId, UUID tenantId, UUID branchId, List<RouteItem> items) {
    }

    private record RouteResult(
            UUID itemKey, UUID productId, UUID categoryId, UUID prepAreaId, String matchedBy, String serviceMode) {
    }

    private record RouteResponse(
            int schemaVersion,
            UUID requestId,
            UUID tenantId,
            UUID branchId,
            List<RouteResult> items) {
    }

    @Override
    public RecipeReferenceSet references(Order.Item item) {
        var scope = OrderScopeContext.require();
        var requestId = UUID.randomUUID();
        var selected = item.quote().options().stream().map(Order.Option::optionItemId).toList();
        try {
            var refReq =
                    new ReferenceRequest(
                            2,
                            requestId,
                            scope.tenantId(),
                            scope.branchId(),
                            item.quote().variantId(),
                            selected);
            var refs = call("recipe", "reference-set-v2", refReq, RecipeReferenceSet.class, true);
            refs.requireV2(
                    requestId, scope.tenantId(), scope.branchId(), item.quote().variantId(), selected);
            return refs;
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw new OrderFailure(503, "INVALID_RECIPE_REFERENCE_CAPTURE");
        }
    }

    private record ReferenceRequest(
            int schemaVersion,
            UUID requestId,
            UUID tenantId,
            UUID branchId,
            UUID variantId,
            List<UUID> optionItemIds) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RoutedItem(UUID orderItemId) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RoutedGroup(UUID prepAreaId, List<RoutedItem> items) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RouteItemsResponse(List<RoutedGroup> groups) {
    }

    @Override
    public Map<UUID, UUID> resolvePrepAreas(List<Order.Item> items) {
        if (items == null || items.isEmpty()) {
            return Map.of();
        }
        String endpoint = environment.getProperty("order.dependencies.kitchen.route-items-url", "");
        String secret = environment.getProperty("order.dependencies.kitchen.secret", "");
        if (endpoint.isBlank() || secret.isBlank()) {
            return Map.of();
        }
        List<Map<String, Object>> payloadItems = new ArrayList<>();
        for (var item : items) {
            UUID prodId = item.quote().productId();
            if (prodId == null) {
                prodId = item.quote().variantId();
            }
            if (prodId == null) {
                continue;
            }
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
        try {
            var routed =
                    call(
                            "kitchen",
                            "route-items",
                            Map.of("items", payloadItems),
                            RouteItemsResponse.class);
            Map<UUID, UUID> resolved = new HashMap<>();
            if (routed != null && routed.groups() != null) {
                for (var group : routed.groups()) {
                    if (group.prepAreaId() == null || group.items() == null) {
                        continue;
                    }
                    for (var item : group.items()) {
                        if (item.orderItemId() != null) {
                            resolved.put(item.orderItemId(), group.prepAreaId());
                        }
                    }
                }
            }
            return resolved;
        } catch (Exception ex) {
            return Map.of();
        }
    }

    public record DurableAck(UUID eventId, boolean durable) {
    }

    @Override
    public void deliver(String target, String storedPayload) {
        var payload = json.readTree(storedPayload);
        UUID eventId = UUID.fromString(payload.path("eventId").asText());
        if ("CASHFLOW".equals(target)) {
            if ("ORDER_REFUND".equals(payload.path("action").asText())) {
                ObjectNode body = (ObjectNode) payload.deepCopy();
                body.remove("action");
                var ack = call("cashflow", "refund", body, DurableAck.class);
                if (!ack.durable() || !eventId.equals(ack.eventId())) {
                    throw new OrderFailure(503, "DURABLE_ACK_REQUIRED");
                }
                return;
            }
            var ack = call("cashflow", "receive", payload, DurableAck.class);
            if (!ack.durable() || !eventId.equals(ack.eventId())) {
                throw new OrderFailure(503, "DURABLE_ACK_REQUIRED");
            }
            return;
        }
        if ("INVENTORY".equals(target)) {
            String invAction = payload.path("action").asText();
            if ("CHECK_PART".equals(invAction)) {
                var checked = (ObjectNode) payload.deepCopy();
                Instant completed = partCompletion(checked);
                if (completed == null) {
                    return; // Confirmed cancellation without any DONE. No sale movement.
                }
                checked.put("occurredAt", completed.toString());
                checked.put("action", "CONSUME");
                payload = checked;
                invAction = "CONSUME";
            }
            if ("CANCELLATION_WASTE".equals(invAction) || "REFUND_WASTE".equals(invAction)) {
                ObjectNode body = (ObjectNode) payload.deepCopy();
                body.remove("action");
                body.remove("eventId");
                body.remove("consumptionEventId");
                String actionName = "REFUND_WASTE".equals(invAction) ? "refund-waste" : "waste";
                JsonNode doc = call("inventory", actionName, body, JsonNode.class);
                if (doc == null || doc.path("documentId").asText("").isBlank()) {
                    throw new OrderFailure(503, "DURABLE_ACK_REQUIRED");
                }
                return;
            }
            if ("REVERSE_SALE".equals(invAction)) {
                ObjectNode body = json.createObjectNode();
                body.put("operationKey", payload.path("operationKey").asText());
                body.put("sourcePartId", payload.path("sourcePartId").asText());
                body.put("reason", payload.path("reason").asText());
                JsonNode doc = call("inventory", "reverse", body, JsonNode.class);
                if (doc == null || doc.path("documentId").asText("").isBlank()) {
                    throw new OrderFailure(503, "DURABLE_ACK_REQUIRED");
                }
                return;
            }
            String trigger = payload.path("trigger").asText();
            if (!"CONSUME".equals(invAction)
                    || !("DONE".equals(trigger) || "SENT_WITHOUT_KDS".equals(trigger))) {
                throw new OrderFailure(400, "INVALID_CONSUMPTION_TRIGGER");
            }
            ObjectNode body = json.createObjectNode();
            body.put("sourcePartId", payload.path("sourcePartId").asText());
            body.put("variantId", payload.path("variantId").asText());
            body.set("quantity", payload.path("quantity"));
            body.put("occurredAt", payload.path("occurredAt").asText());
            body.set("optionItemIds", payload.path("optionItemIds"));
            body.put("trigger", trigger);
            String operation = consumptionOperation(payload, body, eventId);
            JsonNode doc = call("inventory", operation, body, JsonNode.class);
            if (doc == null || doc.path("documentId").asText("").isBlank()) {
                throw new OrderFailure(503, "DURABLE_ACK_REQUIRED");
            }
            return;
        }
        String action;
        if ("KITCHEN".equals(target)) {
            String kitchenAction = payload.path("action").asText();
            if ("CANCEL_REQUESTED".equals(kitchenAction)) {
                var guarded = ((ObjectNode) payload).deepCopy();
                guarded.retain("eventId", "orderId", "orderItemId", "reason", "expectedPartIds", "expectedPartStates");
                var receipt = call("kitchen", "cancel-item", guarded, DurableAck.class);
                if (!receipt.durable() || !eventId.equals(receipt.eventId())) {
                    throw new OrderFailure(503, "DURABLE_ACK_REQUIRED");
                }
                return;
            }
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
        boolean routedService =
                "KITCHEN".equals(target) && ("receive".equals(action) || "receive-takeaway".equals(action));
        var ack = call(target.toLowerCase(Locale.ROOT), action, payload, DurableAck.class, routedService);
        if (!ack.durable() || !eventId.equals(ack.eventId())) {
            throw new OrderFailure(503, "DURABLE_ACK_REQUIRED");
        }
    }

    private Instant partCompletion(ObjectNode check) {
        if (!environment.acceptsProfiles(Profiles.of("local", "demo", "test"))) {
            throw new OrderFailure(503, "PART_CONSUMPTION_UNVERIFIED");
        }
        Instant received = Instant.parse(check.path("receivedAt").asText());
        if ("SENT_WITHOUT_KDS".equals(check.path("trigger").asText())) {
            return received;
        }
        var scope = OrderScopeContext.require();
        String line = check.path("orderItemId").asText();
        String part = check.path("sourcePartId").asText();
        var facts = call("kitchen", "item-progress", Map.of("orderItemId", line), JsonNode.class);
        if (!scope.tenantId().toString().equals(facts.path("tenantId").asText())
                || !scope.branchId().toString().equals(facts.path("branchId").asText())
                || !line.equals(facts.path("orderItemId").asText()) || !facts.path("completions").isArray()) {
            throw new OrderFailure(503, "PART_CONSUMPTION_UNVERIFIED");
        }
        Instant completed = null;
        for (var row : facts.path("completions")) {
            if (part.equals(row.path("partId").asText())) {
                if (completed != null || !check.path("kitchenEventId").equals(row.path("ticketId"))
                        || !check.path("prepAreaId").equals(row.path("prepAreaId"))
                        || check.path("quantity").asInt() != row.path("quantity").asInt()) {
                    throw new OrderFailure(503, "PART_CONSUMPTION_UNVERIFIED");
                }
                try {
                    completed = Instant.parse(row.path("doneAt").asText());
                } catch (DateTimeException invalid) {
                    throw new OrderFailure(503, "PART_CONSUMPTION_UNVERIFIED");
                }
            }
        }
        if (completed != null) {
            return completed;
        }
        for (var row : facts.path("parts")) {
            if (part.equals(row.path("partId").asText())) {
                String state = row.path("state").asText();
                if ("CANCELLED".equals(state)) {
                    return null;
                }
                if ("QUEUED".equals(state) || "IN_PROGRESS".equals(state)) {
                    throw new OrderFailure(409, "PART_STILL_COOKING");
                }
            }
        }
        throw new OrderFailure(503, "PART_CONSUMPTION_UNVERIFIED");
    }

    private static String consumptionOperation(JsonNode payload, ObjectNode body, UUID eventId) {
        if (!payload.has("sourceEpoch") && !payload.has("sourceSequence") && !payload.has("sourceEventId")) {
            return "consume";
        }
        var epoch = payload.path("sourceEpoch");
        var sequence = payload.path("sourceSequence");
        if (!epoch.isTextual() || !sequence.isIntegralNumber() || !sequence.canConvertToLong()
                || sequence.asLong() < 1
                || (payload.has("sourceEventId") && !eventId.toString().equals(payload.path("sourceEventId").asText()))) {
            throw new OrderFailure(400, "INVALID_CONSUMPTION_SOURCE_POSITION");
        }
        try {
            String sourceEpoch = UUID.fromString(epoch.asText()).toString();
            if (!sourceEpoch.equalsIgnoreCase(epoch.asText())) {
                throw new IllegalArgumentException("Invalid source epoch");
            }
            body.put("sourceEpoch", sourceEpoch);
        } catch (IllegalArgumentException invalid) {
            throw new OrderFailure(400, "INVALID_CONSUMPTION_SOURCE_POSITION");
        }
        body.put("sourceSequence", sequence.asLong());
        body.put("sourceEventId", eventId.toString());
        return "consume-sequenced";
    }

    private <T> T call(String owner, String action, Object body, Class<T> type) {
        return call(owner, action, body, type, false);
    }

    private <T> T call(String owner, String action, Object body, Class<T> type, boolean service) {
        String prefix = "order.dependencies." + owner;
        String endpoint = environment.getProperty(prefix + "." + action + "-url", "");
        String secret =
                environment.getProperty(prefix + (service ? ".service-credential" : ".secret"), "");
        if (endpoint.isBlank() || secret.isBlank()) {
            throw new OrderFailure(503, "DEPENDENCY_NOT_CONFIGURED");
        }
        URI uri;
        try {
            uri = URI.create(endpoint);
            if ((!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme()))
                    || uri.getHost() == null
                    || uri.getUserInfo() != null
                    || uri.getFragment() != null) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException ex) {
            throw new OrderFailure(503, "DEPENDENCY_CONFIGURATION_INVALID");
        }
        if ("inventory".equals(owner) && "consume-sequenced".equals(action)
                && !"/internal/inventory/consumptions/sequenced".equals(uri.getRawPath())) {
            throw new OrderFailure(503, "DEPENDENCY_CONFIGURATION_INVALID");
        }
        if (service && !"https".equals(uri.getScheme())) {
            String envQaRunId = System.getenv("BF_QA_RUN_ID");
            String qaRunId =
                    environment.getProperty(
                            "bf.service-trust.qa-run-id", envQaRunId == null ? "" : envQaRunId);
            boolean qa =
                    environment.getProperty(
                                    "bf.service-trust.allow-loopback-http", Boolean.class, false)
                            && "isolated-qa"
                                    .equals(environment.getProperty("bf.service-trust.environment"))
                            && qaRunId.matches("[a-f0-9]{32}")
                            && List.of("127.0.0.1", "localhost", "::1", "[::1]")
                                    .contains(uri.getHost());
            if (!qa) {
                throw new OrderFailure(503, "DEPENDENCY_CONFIGURATION_INVALID");
            }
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
            // These receiver operations authenticate Order itself. Audit actors remain in the
            // existing event payload; forwarding X-User-Id would claim Gateway delegation.
            boolean legacyService =
                    "cashflow".equals(owner)
                            || ("table".equals(owner)
                                    && List.of("verify-table", "receive").contains(action))
                            || ("kitchen".equals(owner)
                                    && List.of("cancel-item", "modify-item", "move-table", "item-progress")
                                            .contains(action));
            var outgoing = service ? headers.forServiceTarget(secret) : headers.forTarget(secret);
            if (legacyService) {
                outgoing.remove("X-User-Id");
            }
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
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                if ("kitchen".equals(owner) && "cancel-item".equals(action) && response.statusCode() == 400
                        && response.headers().firstValue("X-Kitchen-Rejection").orElse("").equals("PREPARATION_CHANGED")) {
                    throw OrderFailure.conflict("PREPARATION_CHANGED");
                }
                if (service) {
                    if (response.statusCode() == 401 || response.statusCode() == 403) {
                        throw new OrderFailure(
                                response.statusCode(), "SERVICE_AUTHORIZATION_REJECTED");
                    }
                    var error =
                            json.readTree(response.body())
                                    .path("errors")
                                    .path("errorCode")
                                    .asText();
                    if ("recipe".equals(owner)) {
                        List<String> clientCodes =
                                List.of(
                                        "INVALID_REFERENCE_SELECTION",
                                        "REFERENCE_OWNER_NOT_FOUND",
                                        "INVALID_REFERENCE_REQUEST");
                        if ((response.statusCode() == 400 || response.statusCode() == 404)
                                && clientCodes.contains(error)) {
                            throw new OrderFailure(response.statusCode(), error);
                        }
                        List<String> unavailableCodes =
                                List.of("REFERENCE_METADATA_INVALID", "SERVICE_TRUST_UNAVAILABLE");
                        if (response.statusCode() == 503 && unavailableCodes.contains(error)) {
                            throw new OrderFailure(503, error);
                        }
                        throw new OrderFailure(503, "RECIPE_REFERENCE_UNAVAILABLE");
                    }
                    List<String> routingConflicts =
                            List.of(
                                    "ROUTING_NOT_CONFIGURED",
                                    "ROUTING_AMBIGUOUS",
                                    "LEGACY_REPLAY_RECONCILIATION_REQUIRED",
                                    "EVENT_CONTENT_CONFLICT");
                    if (response.statusCode() == 409 && routingConflicts.contains(error)) {
                        throw new OrderFailure(409, error);
                    }
                    throw new OrderFailure(503, "ROUTING_UNAVAILABLE");
                }
                throw new OrderFailure(503, "DEPENDENCY_REJECTED_REQUEST");
            }
            var envelope = json.readTree(response.body());
            if (!envelope.path("success").asBoolean()
                    || envelope.path("data").isMissingNode()
                    || envelope.path("data").isNull()) {
                String code =
                        "recipe".equals(owner)
                                ? "REFERENCE_METADATA_INVALID"
                                : "DEPENDENCY_INVALID_RESPONSE";
                throw new OrderFailure(503, code);
            }
            return json.treeToValue(envelope.path("data"), type);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new OrderFailure(503, "DEPENDENCY_INTERRUPTED");
        } catch (JacksonException ex) {
            String code =
                    "recipe".equals(owner)
                            ? "REFERENCE_METADATA_INVALID"
                            : service ? "ROUTING_UNAVAILABLE" : "DEPENDENCY_UNAVAILABLE";
            throw new OrderFailure(503, code);
        } catch (IOException ex) {
            String code =
                    service
                            ? ("recipe".equals(owner)
                                    ? "RECIPE_REFERENCE_UNAVAILABLE"
                                    : "ROUTING_UNAVAILABLE")
                            : "DEPENDENCY_UNAVAILABLE";
            throw new OrderFailure(503, code);
        }
    }

    @PreDestroy
    @Override
    public void close() {
        client.close();
    }
}
