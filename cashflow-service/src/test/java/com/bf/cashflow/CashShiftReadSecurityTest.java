package com.bf.cashflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bf.cashflow.cashbook.CashbookService;
import com.bf.cashflow.cashbook.CashbookStore;
import com.bf.cashflow.shift.CounterService;
import com.bf.cashflow.shift.Settlement;
import com.bf.cashflow.shift.CounterStore;
import com.bf.cashflow.shift.ShiftPolicyService;
import com.bf.cashflow.shift.ShiftPolicyStore;
import com.bf.common.multitenancy.TenantContextHolder;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Actual servlet/security chain; service mock proves denial happens before database access. */
@ImportAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "server.address=127.0.0.1",
            "spring.flyway.enabled=false",
            "cashflow.inventory-secret=qa-expense-only",
            "cashflow.order-secret=qa-service-only",
            "security.internal.secret-key=qa-gateway-only"
        })
class CashShiftReadSecurityTest {
    private static final String SECRET = "qa-gateway-only";
    private static final UUID TENANT = UUID.randomUUID(),
            BRANCH = UUID.randomUUID(),
            USER = UUID.randomUUID(),
            SHIFT = UUID.randomUUID();
    private static final JsonMapper JSON = JsonMapper.builder().findAndAddModules().build();
    private static final HttpClient CLIENT =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    @Value("${local.server.port}")
    int port;

    @MockitoBean CounterService counterService;
    @MockitoBean Settlement settlement;
    @MockitoBean CounterStore counterStore;
    @MockitoBean ShiftPolicyStore policyStore;
    @MockitoBean ShiftPolicyService policyService;
    @MockitoBean CashbookStore cashbookStore;
    @MockitoBean CashbookService cashbookService;

    @MockitoBean private CashShiftStore shiftStore;

    @MockitoBean private ReceiptExpenseStore receiptStore;

    @MockitoBean CashShiftService service;
    @MockitoBean ReceiptExpenseService receipts;
    @MockitoBean OrderPaymentStore paymentStore;
    private CashShiftService.ShiftView view;

    @BeforeEach
    void setup() {
        reset(service, receipts);
        view =
                new CashShiftService.ShiftView(
                        SHIFT,
                        TENANT,
                        BRANCH,
                        "OPEN",
                        USER,
                        Instant.parse("2026-11-23T01:00:00Z"),
                        null,
                        null,
                        BigDecimal.ZERO,
                        null);
    }

    @AfterEach
    void clear() {
        TenantContextHolder.clear();
    }

    @AfterAll
    static void stopClient() {
        CLIENT.close();
    }

    private HttpRequest.Builder request(
            String path,
            String role,
            String credential,
            String tenant,
            String branch,
            String user) {
        var request =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .timeout(Duration.ofSeconds(15));
        if (role != null) {
            request.header("X-User-Role", role);
        }
        if (credential != null) {
            request.header("X-Internal-Secret", credential);
        }
        if (tenant != null) {
            request.header("X-Tenant-Id", tenant);
        }
        if (branch != null) {
            request.header("X-Branch-Id", branch);
        }
        if (user != null) {
            request.header("X-User-Id", user);
        }
        return request;
    }

    private HttpRequest.Builder delegated(String path, String role) {
        return request(path, role, SECRET, TENANT.toString(), BRANCH.toString(), USER.toString());
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void rawScopeAndServiceOnlyCredentialDoNotAuthorizePublicRead() throws Exception {
        for (String credential : new String[] {null, "qa-service-only", SECRET}) {
            assertThat(
                            send(request(
                                                    "/api/v1/shifts/current",
                                                    null,
                                                    credential,
                                                    TENANT.toString(),
                                                    BRANCH.toString(),
                                                    null)
                                            .GET())
                                    .statusCode())
                    .isEqualTo(401);
        }
        assertThat(
                        send(request(
                                                "/api/v1/shifts/current",
                                                null,
                                                null,
                                                TENANT.toString(),
                                                BRANCH.toString(),
                                                null)
                                        .header("Authorization", "Bearer unsupported-token")
                                        .GET())
                                .statusCode())
                .isEqualTo(401);
        assertThat(
                        send(request(
                                                "/api/v1/shifts/current",
                                                null,
                                                null,
                                                TENANT.toString(),
                                                BRANCH.toString(),
                                                null)
                                        .method("HEAD", HttpRequest.BodyPublishers.noBody()))
                                .statusCode())
                .isEqualTo(401);
        verifyNoInteractions(service, receipts);
    }

    @Test
    void forgedDelegationIsDeniedBeforeService() throws Exception {
        for (String credential : new String[] {null, "wrong-qa-secret"}) {
            assertThat(
                            send(request(
                                                    "/api/v1/shifts/current",
                                                    "CASHIER",
                                                    credential,
                                                    UUID.randomUUID().toString(),
                                                    UUID.randomUUID().toString(),
                                                    USER.toString())
                                            .GET())
                                    .statusCode())
                    .isEqualTo(401);
        }
        verifyNoInteractions(service, receipts);
    }

    @Test
    void allowedReadRolesUseVerifiedScopeAndIgnoreQuerySelectedScope() throws Exception {
        when(service.findCurrentOpenShift(TENANT, BRANCH)).thenReturn(Optional.of(view));
        for (String role : List.of("OWNER", "MANAGER", "CASHIER", "WAITER")) {
            var response =
                    send(
                            delegated(
                                            "/api/v1/shifts/current?tenantId="
                                                    + UUID.randomUUID()
                                                    + "&branchId="
                                                    + UUID.randomUUID(),
                                            role)
                                    .GET());
            assertThat(response.statusCode()).isEqualTo(200);
            var body = JSON.readTree(response.body());
            assertThat(body.at("/success").asBoolean()).isTrue();
            assertThat(body.at("/data/shiftId").asText()).isEqualTo(SHIFT.toString());
            assertThat(body.at("/data/tenantId").asText()).isEqualTo(TENANT.toString());
            assertThat(body.at("/data/branchId").asText()).isEqualTo(BRANCH.toString());
        }
        assertThat(
                        send(delegated("/api/v1/shifts/current", "WAITER")
                                        .method("HEAD", HttpRequest.BodyPublishers.noBody()))
                                .statusCode())
                .isEqualTo(200);
        verify(service, times(5)).findCurrentOpenShift(TENANT, BRANCH);
        verify(service, never()).openShift(any(), any(), any(), any());
    }

    @Test
    void missingScopeInvalidIdentityAndUnapprovedRolesAreForbidden() throws Exception {
        for (String role :
                List.of("KITCHEN", "ADMIN", "SUPER_ADMIN", "SUPPORT", "PLATFORM_ADMIN")) {
            assertThat(send(delegated("/api/v1/shifts/current", role).GET()).statusCode())
                    .isEqualTo(403);
        }
        assertThat(
                        send(request(
                                                "/api/v1/shifts/current",
                                                "CASHIER",
                                                SECRET,
                                                null,
                                                BRANCH.toString(),
                                                USER.toString())
                                        .GET())
                                .statusCode())
                .isEqualTo(403);
        assertThat(
                        send(request(
                                                "/api/v1/shifts/current",
                                                "CASHIER",
                                                SECRET,
                                                TENANT.toString(),
                                                null,
                                                USER.toString())
                                        .GET())
                                .statusCode())
                .isEqualTo(403);
        assertThat(
                        send(request(
                                                "/api/v1/shifts/current",
                                                "CASHIER",
                                                SECRET,
                                                TENANT.toString(),
                                                BRANCH.toString(),
                                                null)
                                        .GET())
                                .statusCode())
                .isEqualTo(403);
        assertThat(
                        send(request(
                                                "/api/v1/shifts/current",
                                                "CASHIER",
                                                SECRET,
                                                TENANT.toString(),
                                                BRANCH.toString(),
                                                "invalid-user")
                                        .GET())
                                .statusCode())
                .isEqualTo(403);
        assertThat(
                        send(delegated("/api/v1/shifts/current", "CASHIER")
                                        .header("X-Branch-Id", UUID.randomUUID().toString())
                                        .GET())
                                .statusCode())
                .isEqualTo(403);
        assertThat(
                        send(delegated("/api/v1/shifts/current", "CASHIER")
                                        .header("X-Tenant-Id", UUID.randomUUID().toString())
                                        .GET())
                                .statusCode())
                .isEqualTo(403);
        verifyNoInteractions(service, receipts);
    }

    @Test
    void noOpenShiftRetainsSuccessfulEmptyEnvelope() throws Exception {
        when(service.findCurrentOpenShift(TENANT, BRANCH)).thenReturn(Optional.empty());
        var response = send(delegated("/api/v1/shifts/current", "WAITER").GET());
        assertThat(response.statusCode()).isEqualTo(200);
        var body = JSON.readTree(response.body());
        assertThat(body.at("/success").asBoolean()).isTrue();
        assertThat(body.at("/code").asInt()).isEqualTo(200);
        assertThat(body.at("/data").isMissingNode() || body.at("/data").isNull()).isTrue();
    }

    @Test
    void waiterReadNeverAuthorizesOpenOrClose() throws Exception {
        when(service.findCurrentOpenShift(TENANT, BRANCH)).thenReturn(Optional.of(view));
        assertThat(send(delegated("/api/v1/shifts/current", "WAITER").GET()).statusCode())
                .isEqualTo(200);
        assertThat(
                        send(delegated("/api/v1/shifts/open", "WAITER")
                                        .header("Content-Type", "application/json")
                                        .POST(HttpRequest.BodyPublishers.ofString("{}")))
                                .statusCode())
                .isEqualTo(403);
        assertThat(
                        send(delegated("/api/v1/shifts/" + SHIFT + "/close", "WAITER")
                                        .header("Content-Type", "application/json")
                                        .POST(
                                                HttpRequest.BodyPublishers.ofString(
                                                        JSON.writeValueAsString(
                                                                Map.of("actualCashBalance", 0)))))
                                .statusCode())
                .isEqualTo(403);
        verify(service, never()).openShift(any(), any(), any(), any());
        verify(service, never()).closeShift(any(), any(), any(), any(), any());
    }

    @Test
    void existingOperatorMutationsAndServiceVerifyRemainCompatible() throws Exception {
        when(service.openShift(TENANT, BRANCH, USER, BigDecimal.ZERO)).thenReturn(view);
        when(service.closeShift(TENANT, BRANCH, SHIFT, USER, BigDecimal.ZERO)).thenReturn(view);
        when(service.verifyShift(TENANT, BRANCH, SHIFT)).thenReturn(view);
        for (String role : List.of("OWNER", "MANAGER", "CASHIER")) {
            assertThat(
                            send(delegated("/api/v1/shifts/open", role)
                                            .header("Content-Type", "application/json")
                                            .POST(HttpRequest.BodyPublishers.ofString("{}")))
                                    .statusCode())
                    .isEqualTo(200);
            assertThat(
                            send(delegated("/api/v1/shifts/" + SHIFT + "/close", role)
                                            .header("Content-Type", "application/json")
                                            .POST(
                                                    HttpRequest.BodyPublishers.ofString(
                                                            JSON.writeValueAsString(
                                                                    Map.of(
                                                                            "actualCashBalance",
                                                                            0)))))
                                    .statusCode())
                    .isEqualTo(200);
        }
        assertThat(
                        send(request(
                                                "/internal/cashflow/verify-shift",
                                                null,
                                                "qa-service-only",
                                                TENANT.toString(),
                                                BRANCH.toString(),
                                                null)
                                        .header("Content-Type", "application/json")
                                        .POST(
                                                HttpRequest.BodyPublishers.ofString(
                                                        JSON.writeValueAsString(
                                                                Map.of("shiftId", SHIFT)))))
                                .statusCode())
                .isEqualTo(200);
        verify(service, times(3)).openShift(TENANT, BRANCH, USER, BigDecimal.ZERO);
        verify(service, times(3)).closeShift(TENANT, BRANCH, SHIFT, USER, BigDecimal.ZERO);
        verify(service).verifyShift(TENANT, BRANCH, SHIFT);
        String expense =
                JSON.writeValueAsString(
                        Map.of(
                                "schemaVersion",
                                1,
                                "eventId",
                                UUID.randomUUID(),
                                "tenantId",
                                TENANT,
                                "branchId",
                                BRANCH,
                                "receiptId",
                                UUID.randomUUID(),
                                "fund",
                                "CASH",
                                "amount",
                                100));
        assertThat(
                        send(request("/internal/receipt-expenses", null, null, null, null, null)
                                        .header("Content-Type", "application/json")
                                        .header("X-Inventory-Secret", "qa-expense-only")
                                        .POST(HttpRequest.BodyPublishers.ofString(expense)))
                                .statusCode())
                .isEqualTo(200);
        assertThat(
                        send(request("/internal/receipt-expenses", null, null, null, null, null)
                                        .header("Content-Type", "application/json")
                                        .header("X-Inventory-Secret", "wrong-qa-secret")
                                        .POST(HttpRequest.BodyPublishers.ofString(expense)))
                                .statusCode())
                .isEqualTo(401);
        verify(receipts).receive(any());
    }

    @Test
    void controllerRejectsHeaderVersusBoundScopeConflictBeforeService() {
        TenantContextHolder.setTenantId(TENANT);
        TenantContextHolder.setBranchId(BRANCH);
        var controller = new CashShiftController(service);
        assertThatThrownBy(() -> controller.getCurrentShift(UUID.randomUUID(), BRANCH))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.getCurrentShift(TENANT, UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(service);
    }
}
