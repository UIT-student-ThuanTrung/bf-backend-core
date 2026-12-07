package com.bf.cashflow;

import static org.assertj.core.api.Assertions.assertThat;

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
            String output = System.getProperty("cashflow.openapi.output");
            if (output != null) {
                Files.writeString(Path.of(output), response.body());
            }
        }
    }
}
