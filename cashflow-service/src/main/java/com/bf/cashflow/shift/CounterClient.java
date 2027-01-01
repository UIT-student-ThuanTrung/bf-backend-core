package com.bf.cashflow.shift;

import java.time.Instant;
import java.util.Map;
import com.bf.cashflow.cashbook.CashbookApi.Scope;
import com.bf.cashflow.shift.CounterService.Counter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Component
public class CounterClient {
    private final RestClient http;
    private final String order;
    private final String gateway;
    private final String orderSecret;
    private final String auth;
    private final String inventory;
    private final String secret;

    public CounterClient(
            @Value("${services.order.url:}") String order,
            @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:}}") String gateway,
            @Value("${cashflow.order-secret}") String orderSecret,
            @Value("${services.auth.url:}") String auth,
            @Value("${services.inventory.url:}") String inventory,
            @Value("${cashflow.inventory-secret}") String secret) {
        this.order = order;
        this.gateway = gateway;
        this.orderSecret = orderSecret;
        this.auth = auth;
        this.inventory = inventory;
        this.secret = secret;
        var factory =
                new JdkClientHttpRequestFactory(
                        HttpClient.newBuilder()
                                .connectTimeout(Duration.ofSeconds(2))
                                .followRedirects(HttpClient.Redirect.NEVER)
                                .build());
        factory.setReadTimeout(Duration.ofSeconds(4));
        this.http = RestClient.builder().requestFactory(factory).build();
    }

    private static URI endpoint(String base, String path) {
        URI url = URI.create(base);
        if (url.getHost() == null
                || url.getUserInfo() != null
                || url.getQuery() != null
                || url.getFragment() != null
                || !Set.of("", "/").contains(url.getPath())
                || !("https".equals(url.getScheme())
                        || ("http".equals(url.getScheme())
                                && Set.of("localhost", "127.0.0.1", "[::1]")
                                        .contains(url.getHost())))) {
            throw unavailable();
        }
        return url.resolve(path);
    }

    private record Context(UUID actorId, UUID tenantId, UUID branchId, Counter device) {}

    private record ContextResult(boolean success, Context data) {}

    private record Transition(
            UUID tenantId, UUID branchId, UUID shiftId, String label, String phase) {}

    private record Result(boolean success, Transition data) {}

    Counter current(Scope scope, String authorization) {
        try {
            var result =
                    http.get()
                            .uri(endpoint(auth, "/api/v1/auth/pos-devices/current"))
                            .header(HttpHeaders.AUTHORIZATION, authorization)
                            .retrieve()
                            .body(ContextResult.class);
            if (result == null || !result.success() || result.data() == null) {
                throw unavailable();
            }
            var c = result.data();
            var pos = c.device();
            if (!scope.actor().equals(c.actorId())
                    || !scope.tenant().equals(c.tenantId())
                    || !scope.branch().equals(c.branchId())
                    || pos == null
                    || !scope.tenant().equals(pos.tenantId())
                    || !scope.branch().equals(pos.branchId())
                    || !"ACTIVE".equals(pos.status())
                    || !"POS".equals(pos.deviceType())
                    || pos.deviceId() == null
                    || pos.label() == null
                    || pos.label().isBlank()) {
                throw new ResponseStatusException(
                        HttpStatus.FORBIDDEN, "Cần gắn quầy đang hoạt động.");
            }
            return pos;
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 401 || failure.getStatusCode().value() == 403) {
                throw new ResponseStatusException(
                        failure.getStatusCode(), "Phiên quầy không hợp lệ.");
            }
            throw unavailable();
        } catch (RestClientException failure) {
            throw unavailable();
        }
    }

    void transition(Scope scope, Counter pos, UUID id, String phase) {
        var request = new Transition(scope.tenant(), scope.branch(), id, pos.label(), phase);
        try {
            var result =
                    http.post()
                            .uri(endpoint(inventory, "/internal/inventory/receipt-drawers"))
                            .header("X-Internal-Secret", secret)
                            .body(request)
                            .retrieve()
                            .body(Result.class);
            if (result == null || !result.success() || !request.equals(result.data())) {
                throw unavailable();
            }
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 409) {
                throw CounterService.conflict(
                        "Két đang chờ đối soát. Thử lại cùng ca sau khi đồng bộ.");
            }
            throw unavailable();
        } catch (RestClientException failure) {
            throw unavailable();
        }
    }

    public record ClosingConflict(boolean success, int code, String message, Blockers data,
            Map<String, String> errors, Instant timestamp) {}

    public record Blocker(UUID orderId, UUID tableId, String queueNo, String reason) {}

    public record Blockers(UUID shiftId, List<Blocker> orders, boolean more) {}

    private record BlockedShift(UUID tenantId, UUID branchId, UUID shiftId, List<Blocker> orders, boolean more) {}

    private record ConflictResult(Map<String, String> errors, BlockedShift data) {}

    public static final class PendingOrders extends ResponseStatusException {
        private final Blockers details;

        PendingOrders(Blockers details) {
            super(HttpStatus.CONFLICT, "Còn đơn cần kiểm tra trước khi chốt ca.");
            this.details = details;
        }

        public Blockers details() {
            return details;
        }
    }

    static ResponseStatusException pending(RestClientResponseException failure, Scope scope, UUID shift) {
        ConflictResult result;
        try {
            result = failure.getResponseBodyAs(ConflictResult.class);
        } catch (RestClientException | IllegalStateException invalid) {
            return CounterService.conflict("Còn đơn chưa thanh toán hoặc đang ghi sổ.");
        }
        if (result == null || result.errors() == null
                || !"SHIFT_ORDERS_PENDING".equals(result.errors().get("code"))) {
            return CounterService.conflict("Còn đơn chưa thanh toán hoặc đang ghi sổ.");
        }
        var data = result.data();
        if (data == null || !scope.tenant().equals(data.tenantId())
                || !scope.branch().equals(data.branchId()) || !shift.equals(data.shiftId())
                || data.orders() == null || data.orders().isEmpty() || data.orders().size() > 50
                || data.orders().stream().anyMatch(row -> row == null || row.orderId() == null
                    || row.reason() == null || !Set.of("DRAFT", "PENDING", "POSTING").contains(row.reason())
                    || (row.queueNo() != null && !row.queueNo().matches("[0-9]{3,10}")))) {
            throw unavailable();
        }
        return new PendingOrders(new Blockers(shift, data.orders(), data.more()));
    }

    private record SealResult(boolean success, Settlement.Sales data) {}

    Settlement.Sales seal(Scope scope, UUID shift) {
        return summary(scope, shift, false);
    }

    Settlement.Sales summary(Scope scope, UUID shift, boolean preview) {
        if (gateway.isBlank() || orderSecret.isBlank()) {
            throw unavailable();
        }
        try {
            var result =
                    http.post()
                            .uri(
                                    endpoint(
                                            order,
                                            "/internal/v1/orders/shifts/"
                                                    + shift
                                                    + "/seal?preview="
                                                    + preview))
                            .header("X-Internal-Secret", gateway)
                            .header("X-Cashflow-Credential", orderSecret)
                            .header("X-Tenant-Id", scope.tenant().toString())
                            .header("X-Branch-Id", scope.branch().toString())
                            .retrieve()
                            .body(SealResult.class);
            if (result == null
                    || !result.success()
                    || result.data() == null
                    || !result.data().matches(scope, shift)) {
                throw unavailable();
            }
            return result.data();
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 409) {
                if (preview) {
                    throw pending(failure, scope, shift);
                }
                throw CounterService.conflict("Còn đơn chưa thanh toán hoặc đang ghi sổ.");
            }
            throw unavailable();
        } catch (RestClientException failure) {
            throw unavailable();
        }
    }

    private record Verify(UUID shiftId, UUID closer, String pin, String reason) {
        @Override
        public String toString() {
            return "Shift confirmation";
        }
    }

    private record Approval(
            UUID tenantId, UUID branchId, UUID actorId, UUID shiftId, String decision) {}

    private record ApprovalResult(boolean success, Approval data) {}

    void authorize(
            Scope scope, String authorization, UUID shift, UUID closer, String pin, String reason) {
        if (gateway.isBlank()) {
            throw unavailable();
        }
        try {
            var response =
                    http.post()
                            .uri(endpoint(auth, "/internal/cashflow/shift-pin"))
                            .header(HttpHeaders.AUTHORIZATION, authorization)
                            .header("X-Internal-Secret", gateway)
                            .body(new Verify(shift, closer, pin, reason))
                            .retrieve()
                            .body(ApprovalResult.class);
            if (response == null || !response.success() || response.data() == null) {
                throw unavailable();
            }
            var verified = response.data();
            if (!scope.tenant().equals(verified.tenantId())
                    || !scope.branch().equals(verified.branchId())
                    || !scope.actor().equals(verified.actorId())
                    || !shift.equals(verified.shiftId())) {
                throw unavailable();
            }
            if (!(closer == null ? "FORCE_CLOSE_VERIFIED" : "VARIANCE_VERIFIED")
                    .equals(verified.decision())) {
                throw denied();
            }
        } catch (RestClientResponseException error) {
            if (error.getStatusCode().value() == 401 || error.getStatusCode().value() == 403) {
                throw denied();
            }
            throw unavailable();
        } catch (RestClientException error) {
            throw unavailable();
        }
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(
                HttpStatus.FORBIDDEN, "Chưa xác nhận được PIN hoặc quyền thao tác.");
    }

    private record Devices(boolean success, List<Counter> data) {}

    List<Counter> devices(UUID tenant, UUID branch) {
        if (gateway.isBlank()) {
            throw unavailable();
        }
        try {
            var response =
                    http.get()
                            .uri(endpoint(auth, "/internal/cashflow/branch-devices"))
                            .header("X-Internal-Secret", gateway)
                            .header("X-User-Role", "INTERNAL")
                            .header("X-Tenant-Id", tenant.toString())
                            .header("X-Branch-Id", branch.toString())
                            .retrieve()
                            .body(Devices.class);
            if (response == null
                    || !response.success()
                    || response.data() == null
                    || response.data().stream()
                            .anyMatch(
                                    d ->
                                            d == null
                                                    || d.deviceId() == null
                                                    || !tenant.equals(d.tenantId())
                                                    || !branch.equals(d.branchId())
                                                    || !"POS".equals(d.deviceType())
                                                    || !("ACTIVE".equals(d.status())
                                                            || "REVOKED".equals(d.status())))) {
                throw unavailable();
            }
            return response.data();
        } catch (RestClientException failure) {
            throw unavailable();
        }
    }

    public String deviceStatus(UUID tenant, UUID branch, UUID device) {
        return devices(tenant, branch).stream()
                .filter(pos -> device.equals(pos.deviceId()))
                .map(Counter::status)
                .findFirst()
                .orElseThrow(CounterClient::unavailable);
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE, "Chưa xác minh được trạng thái quầy.");
    }
}
