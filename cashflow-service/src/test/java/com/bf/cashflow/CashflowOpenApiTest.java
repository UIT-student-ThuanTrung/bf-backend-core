package com.bf.cashflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.bf.cashflow.cashbook.CashbookService;
import com.bf.cashflow.cashbook.CashbookStore;
import com.bf.cashflow.shift.CounterService;
import com.bf.cashflow.shift.Settlement;
import com.bf.cashflow.shift.CounterStore;
import com.bf.cashflow.shift.ShiftPolicyService;
import com.bf.cashflow.shift.ShiftPolicyStore;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

@ImportAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "server.address=127.0.0.1",
            "spring.flyway.enabled=false",
            "cashflow.inventory-secret=test-cashflow-export-only"
        })
class CashflowOpenApiTest {
    @MockitoBean CounterService counterService;
    @MockitoBean Settlement settlement;
    @MockitoBean CounterStore counterStore;
    @MockitoBean ShiftPolicyStore policyStore;
    @MockitoBean ShiftPolicyService policyService;
    @MockitoBean CashbookStore cashbookStore;
    @MockitoBean CashbookService cashbookService;

    @MockitoBean private CashShiftStore shiftStore;

    @MockitoBean private ReceiptExpenseStore receiptStore;

    @MockitoBean ReceiptExpenseService service;
    @MockitoBean CashShiftService shiftService;
    @MockitoBean OrderPaymentStore paymentStore;

    @Value("${local.server.port}")
    int port;

    @Test
    void exportsActualCashflowConsumerContract() throws Exception {
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
            var response =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create("http://127.0.0.1:" + port + "/v3/api-docs"))
                                    .timeout(Duration.ofSeconds(15))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            var doc = JsonMapper.builder().build().readTree(response.body());
            assertThat(doc.at("/paths/~1internal~1receipt-expenses/post").isMissingNode())
                    .isFalse();
            for (String field : Set.of("eventId", "tenantId", "branchId", "receiptId")) {
                assertThat(
                                doc.at(
                                                "/components/schemas/Expense/properties/"
                                                        + field
                                                        + "/format")
                                        .asText())
                        .isEqualTo("uuid");
            }
            assertThat(
                            doc.at("/components/schemas/Expense/properties/schemaVersion/minimum")
                                    .asInt())
                    .isEqualTo(1);
            assertThat(
                            doc.at("/components/schemas/Expense/properties/schemaVersion/maximum")
                                    .asInt())
                    .isEqualTo(1);
            assertThat(doc.at("/components/schemas/Expense/properties/fund/pattern").asText())
                    .isEqualTo("CASH|BANK");
            assertThat(
                            doc.at("/paths/~1internal~1cashflow~1receive/post/responses/200")
                                    .isMissingNode())
                    .isFalse();
            assertThat(doc.at("/components/schemas/DurableAck/properties/durable/type").asText())
                    .isEqualTo("boolean");
            assertThat(
                            doc.at(
                                            "/components/schemas/OrderPaidPayload/properties/paymentId/format")
                                    .asText())
                    .isEqualTo("uuid");
            for (String endpoint :
                    Set.of(
                            "~1api~1v1~1shifts~1current/get",
                            "~1api~1v1~1shifts~1open/post",
                            "~1api~1v1~1shifts~1{shiftId}~1close/post",
                            "~1internal~1cashflow~1verify-shift/post")) {
                assertThat(doc.at("/paths/" + endpoint + "/responses/200").isMissingNode())
                        .as(endpoint)
                        .isFalse();
            }
            Set<String> scopeHeaders = new HashSet<>();
            for (var parameter : doc.at("/paths/~1api~1v1~1shifts~1current/get/parameters")) {
                if (Set.of("X-Tenant-Id", "X-Branch-Id")
                        .contains(parameter.path("name").asText())) {
                    assertThat(parameter.path("in").asText()).isEqualTo("header");
                    assertThat(parameter.path("required").asBoolean()).isTrue();
                    scopeHeaders.add(parameter.path("name").asText());
                }
            }
            assertThat(scopeHeaders).containsExactlyInAnyOrder("X-Tenant-Id", "X-Branch-Id");
            for (String endpoint :
                    Set.of(
                            "entries/get",
                            "categories/get",
                            "shift-policy/get",
                            "shift-policy/post",
                            "manual/post",
                            "entries~1{entryId}/get",
                            "entries~1{entryId}~1attachment/get")) {
                var operation = doc.at("/paths/~1api~1v1~1cashbook~1" + endpoint);
                assertThat(operation.at("/responses/200/content").isMissingNode()).isFalse();
                assertThat(operation.path("parameters").toString())
                        .doesNotContain("X-Tenant-Id", "X-Branch-Id", "X-User-Id");
                assertThat(operation.at("/responses/409/content/*~1*/schema/$ref").asText())
                        .isEqualTo("#/components/schemas/ApiResponse");
            }
            assertThat(doc.at("/components/schemas/CashbookBalances/properties/cash/type").asText())
                    .isEqualTo("string");
            assertThat(
                            doc.at("/components/schemas/CashbookEntryView/properties/entryId/type")
                                    .asText())
                    .isEqualTo("string");
            assertThat(
                            doc.at("/components/schemas/CashbookEntryView/properties/amount/type")
                                    .asText())
                    .isEqualTo("string");
            assertThat(
                            doc.at(
                                            "/components/schemas/ManualCashbookEntry/properties/attachment/anyOf/0/$ref")
                                    .asText())
                    .isEqualTo("#/components/schemas/CashbookAttachmentInput");
            assertThat(
                            doc.at(
                                            "/components/schemas/ManualCashbookEntry/properties/attachment/anyOf/1/type")
                                    .asText())
                    .isEqualTo("null");
            assertThat(
                            doc.at(
                                            "/components/schemas/CashbookAttachmentInput/properties/content/maxLength")
                                    .asInt())
                    .isEqualTo(5592408);
            assertThat(
                            doc.at(
                                            "/paths/~1api~1v1~1cashbook~1manual/post/security/0/cashbookBearer")
                                    .isArray())
                    .isTrue();
            assertThat(
                            doc.at(
                                            "/paths/~1api~1v1~1cashbook~1manual/post/responses/403/content/*~1*/schema/$ref")
                                    .asText())
                    .isEqualTo("#/components/schemas/ApiResponse");
            assertThat(doc.at("/components/schemas/ShiftPolicyRevision/required").toString())
                    .contains("blind", "revision", "threshold");
            assertThat(
                            doc.at(
                                            "/components/schemas/ShiftPolicyChange/properties/threshold/pattern")
                                    .asText())
                    .isEqualTo("^(0|[1-9][0-9]*)$");
            assertThat(
                            doc.at(
                                            "/paths/~1api~1v1~1cashbook~1shift-policy/post/responses/200/content/*~1*/schema/$ref")
                                    .asText())
                    .isEqualTo("#/components/schemas/ApiResponseShiftPolicyRevision");
            String output = System.getProperty("cashflow.openapi.output");
            if (output != null) {
                Files.writeString(Path.of(output), response.body());
            }
        }
    }
}
