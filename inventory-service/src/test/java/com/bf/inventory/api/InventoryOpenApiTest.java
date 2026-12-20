package com.bf.inventory.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;

import com.bf.inventory.api.InventoryModels.Ingredient;
import com.bf.inventory.api.InventoryModels.Page;
import com.bf.inventory.api.InventoryModels.Receipt;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.repository.PurchaseRepository;
import com.bf.inventory.repository.StockQueryRepository;
import com.bf.inventory.security.InventoryIdentity;
import com.bf.inventory.service.InventoryService;
import com.bf.inventory.service.PurchaseService;
import com.bf.inventory.service.ReceiptAttachmentService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=false",
            "inventory.internal-secret=test-gateway-only",
            "inventory.recipe-secret=test-recipe-only"
        })
class InventoryOpenApiTest {
    @MockitoBean InventoryRepository repository;
    @MockitoBean InventoryService service;
    @MockitoBean StockQueryRepository stockQueries;
    @MockitoBean PurchaseRepository purchases;
    @MockitoBean PurchaseService purchaseService;
    @MockitoBean ReceiptAttachmentService attachments;

    @Value("${local.server.port}")
    int port;

    @Test
    void exportsImplementedEndpointsFromRunningApplication() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var response =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create("http://localhost:" + port + "/v3/api-docs"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            var doc = JsonMapper.builder().build().readTree(response.body());
            assertThat(doc.at("/paths/~1api~1v1~1ingredients/post").isMissingNode()).isFalse();
            assertThat(
                            doc.at("/paths/~1api~1v1~1ingredients~1{id}~1opening-stock/post")
                                    .isMissingNode())
                    .isFalse();
            assertThat(doc.at("/paths/~1api~1v1~1stock-balances/get").isMissingNode()).isFalse();
            assertThat(doc.at("/paths/~1api~1v1~1stock-movements~1export/get").isMissingNode())
                    .isFalse();
            assertThat(doc.at("/paths/~1api~1v1~1inventory~1stocktakes/post").isMissingNode())
                    .isFalse();
            assertThat(
                            doc.at("/paths/~1api~1v1~1inventory~1stocktakes~1{id}~1approve/post")
                                    .isMissingNode())
                    .isFalse();
            assertThat(
                            doc.at(
                                            "/paths/~1api~1v1~1inventory~1consumption-policies/post/operationId")
                                    .asText())
                    .isEqualTo("quantityPolicyCreate");
            assertThat(
                            doc.at(
                                            "/paths/~1api~1v1~1inventory~1consumption-policies~1{id}~1approvals/post/operationId")
                                    .asText())
                    .isEqualTo("quantityPolicyApprove");
            // Adding stocktake controllers must not rename generated client methods.
            assertThat(doc.at("/paths/~1api~1v1~1ingredients/get/operationId").asText())
                    .isEqualTo("list_1");
            assertThat(doc.at("/paths/~1api~1v1~1ingredients/post/operationId").asText())
                    .isEqualTo("create_2");
            assertThat(
                            doc.at(
                                            "/paths/~1api~1v1~1inventory~1production-batches/post/operationId")
                                    .asText())
                    .isEqualTo("create_1");
            assertThat(
                            doc.at("/paths/~1api~1v1~1stock-receipts~1{id}~1quote/get/operationId")
                                    .asText())
                    .isEqualTo("quote_1");
            assertThat(
                            doc.at(
                                            "/paths/~1api~1v1~1inventory~1production-batches~1{id}/delete/operationId")
                                    .asText())
                    .isEqualTo("cancel");
            assertThat(doc.at("/components/schemas/Receipt/properties/unitCost").isMissingNode())
                    .isFalse();
            assertThat(
                            doc.at("/components/schemas/PurchaseReceipt/properties/lines")
                                    .isMissingNode())
                    .isFalse();
            for (String name :
                    new String[] {
                        "Receipt",
                        "PurchaseReceipt",
                        "ReceiptSummary",
                        "Balance",
                        "Movement",
                        "Stocktake",
                        "Batch",
                        "Document",
                        "Lot"
                    }) {
                for (String field : new String[] {"tenantId", "branchId"}) {
                    assertThat(
                                    doc.at(
                                                    "/components/schemas/"
                                                            + name
                                                            + "/properties/"
                                                            + field
                                                            + "/format")
                                            .asText())
                            .as(name + "." + field)
                            .isEqualTo("uuid");
                }
            }
            assertThat(doc.at("/components/schemas/Movement/properties/sourceDocumentId/format").asText())
                    .isEqualTo("uuid");
            assertThat(doc.at("/paths/~1api~1v1~1ingredients~1pos-usage/get").isMissingNode()).isFalse();
            assertThat(doc.at("/components/schemas/UsageIngredient/properties").size()).isEqualTo(4);
            String output = System.getProperty("inventory.openapi.output");
            if (output != null) {
                Files.writeString(Path.of(output), response.body());
            }
            assertThat(
                            client.send(
                                            HttpRequest.newBuilder(
                                                            URI.create(
                                                                    "http://localhost:"
                                                                            + port
                                                                            + "/api/v1/ingredients"))
                                                    .GET()
                                                    .build(),
                                            HttpResponse.BodyHandlers.ofString())
                                    .statusCode())
                    .isEqualTo(401);
        }
    }

    @Test
    void ingredientSuccessResponsesHaveTypedSchemas() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var response =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create("http://localhost:" + port + "/v3/api-docs"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            var doc = JsonMapper.builder().build().readTree(response.body());
            String[][] operations = {
                {"~1api~1v1~1ingredients", "get", "ApiResponsePageIngredient"},
                {"~1api~1v1~1ingredients~1{id}", "get", "ApiResponseIngredient"},
                {"~1api~1v1~1ingredients~1{id}", "patch", "ApiResponseIngredient"},
                {"~1api~1v1~1ingredients~1{id}~1opening-stock", "post", "ApiResponseReceipt"}
            };
            for (String[] operation : operations) {
                String pointer = "/paths/" + operation[0] + "/" + operation[1] + "/responses";
                var success = doc.at(pointer + "/200");
                assertThat(success.isMissingNode()).as(operation[0] + " " + operation[1]).isFalse();
                assertThat(success.at("/content/*~1*/schema/$ref").asText())
                        .isEqualTo("#/components/schemas/" + operation[2]);
                for (String error :
                        new String[] {"400", "401", "403", "404", "409", "412", "428", "503"}) {
                    assertThat(doc.at(pointer + "/" + error).isMissingNode()).as(error).isFalse();
                }
            }
            assertThat(
                            doc.at(
                                            "/paths/~1api~1v1~1ingredients/post/responses/201/content/*~1*/schema/$ref")
                                    .asText())
                    .isEqualTo("#/components/schemas/ApiResponseIngredient");
        }
    }

    @Test
    void fourIngredientOperationsKeepHttp200AndEnvelopes() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID branch = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var identity = new InventoryIdentity(tenant, branch, user, "OWNER");
        var ingredient =
                new Ingredient(
                        id,
                        tenant,
                        "TEA",
                        "Tea",
                        "RAW",
                        "g",
                        null,
                        null,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        true,
                        1,
                        List.of());
        var receipt =
                new Receipt(
                        UUID.randomUUID(),
                        id,
                        tenant,
                        branch,
                        UUID.randomUUID(),
                        BigDecimal.ONE,
                        BigDecimal.ONE);
        when(service.list(eq(identity), eq(""), isNull(), eq(0), eq(20)))
                .thenReturn(new Page<>(List.of(ingredient), 0, 20, 1, 1));
        when(service.get(identity, id)).thenReturn(ingredient);
        when(service.patch(eq(identity), eq(id), eq("\"old\""), any())).thenReturn(ingredient);
        when(service.opening(eq(identity), eq(id), any())).thenReturn(receipt);
        String[][] requests = {
            {"GET", "/api/v1/ingredients", ""},
            {"GET", "/api/v1/ingredients/" + id, ""},
            {"PATCH", "/api/v1/ingredients/" + id, "{\"name\":\"Tea\"}"},
            {
                "POST",
                "/api/v1/ingredients/" + id + "/opening-stock",
                "{\"confirmKey\":\"" + UUID.randomUUID() + "\",\"quantity\":1,\"unitCost\":1}"
            }
        };
        try (var client = HttpClient.newHttpClient()) {
            for (String[] input : requests) {
                var builder =
                        HttpRequest.newBuilder(URI.create("http://localhost:" + port + input[1]))
                                .header("X-Internal-Secret", "test-gateway-only")
                                .header("X-Tenant-Id", tenant.toString())
                                .header("X-Branch-Id", branch.toString())
                                .header("X-User-Id", user.toString())
                                .header("X-User-Role", "OWNER")
                                .header("If-Match", "\"old\"")
                                .header("Content-Type", "application/json");
                var response =
                        client.send(
                                builder.method(
                                                input[0],
                                                input[2].isEmpty()
                                                        ? HttpRequest.BodyPublishers.noBody()
                                                        : HttpRequest.BodyPublishers.ofString(
                                                                input[2]))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).as(input[0] + " " + input[1]).isEqualTo(200);
                var body = JsonMapper.builder().build().readTree(response.body());
                assertThat(body.path("success").asBoolean()).isTrue();
                assertThat(body.path("data").isObject()).isTrue();
                if (input[1].endsWith("/opening-stock")) {
                    assertThat(body.at("/data/receiptId").asText())
                            .isEqualTo(receipt.receiptId().toString());
                } else if (input[1].equals("/api/v1/ingredients")) {
                    assertThat(body.at("/data/content/0/ingredientId").asText())
                            .isEqualTo(id.toString());
                } else {
                    assertThat(body.at("/data/ingredientId").asText()).isEqualTo(id.toString());
                    assertThat(response.headers().firstValue("ETag"))
                            .contains(InventoryService.etag(ingredient));
                }
            }
        }
    }

    @Test
    void receiptAndImageContractsMatchExistingHttpSemantics() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var response =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create("http://127.0.0.1:" + port + "/v3/api-docs"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            var doc = JsonMapper.builder().build().readTree(response.body());
            var paths = doc.path("paths");
            var create = paths.path("/api/v1/stock-receipts").path("post").path("responses");
            assertThat(create.has("201")).isTrue();
            assertThat(create.has("200")).isFalse();
            assertThat(create.path("201").path("headers").has("ETag")).isTrue();
            assertThat(create.path("201").path("headers").has("Location")).isTrue();
            assertThat(create.path("201").toString()).contains("ApiResponsePurchaseReceipt");
            for (String method : new String[] {"get", "put"}) {
                assertThat(
                                paths.path("/api/v1/stock-receipts/{id}")
                                        .path(method)
                                        .path("responses")
                                        .path("200")
                                        .path("headers")
                                        .has("ETag"))
                        .isTrue();
            }
            assertThat(
                            paths.path("/api/v1/inventory/attachments")
                                    .path("post")
                                    .path("requestBody")
                                    .path("required")
                                    .asBoolean())
                    .isTrue();
            var image =
                    paths.path("/api/v1/inventory/attachments/{id}")
                            .path("get")
                            .path("responses")
                            .path("200")
                            .path("content");
            assertThat(image.size()).isEqualTo(2);
            for (String type : new String[] {"image/png", "image/jpeg"}) {
                assertThat(image.path(type).path("schema").path("format").asText())
                        .isEqualTo("binary");
            }
            assertThat(
                            paths.path("/api/v1/inventory/attachments")
                                    .path("post")
                                    .path("requestBody")
                                    .toString())
                    .contains("multipart/form-data", "required", "file");
        }
    }

    @Test
    void receiptAndImageHttpReturnActualStatusesAndHeaders() throws Exception {
        UUID tenant = UUID.randomUUID(),
                branch = UUID.randomUUID(),
                user = UUID.randomUUID(),
                id = UUID.randomUUID();
        var identity = new InventoryIdentity(tenant, branch, user, "OWNER");
        var draft =
                new PurchaseModels.Receipt(
                        id,
                        tenant,
                        branch,
                        null,
                        "MANUAL",
                        "DRAFT",
                        "PAID",
                        "CASH",
                        BigDecimal.ZERO,
                        0,
                        null,
                        user,
                        Instant.now(),
                        null,
                        null,
                        List.of(),
                        "NONE",
                        null,
                        null,
                        null);
        when(purchaseService.create(eq(identity), any(), any())).thenReturn(draft);
        byte[] image = new byte[] {(byte) 137, 'P', 'N', 'G', 13, 10, 26, 10};
        when(attachments.download(identity, id))
                .thenReturn(new ReceiptAttachmentService.Download("image/png", image));
        try (var client = HttpClient.newHttpClient()) {
            var create =
                    client.send(
                            inventoryRequest("/api/v1/stock-receipts", tenant, branch, user)
                                    .header("Idempotency-Key", UUID.randomUUID().toString())
                                    .header("Content-Type", "application/json")
                                    .POST(
                                            HttpRequest.BodyPublishers.ofString(
                                                    "{\"paymentMode\":\"PAID\",\"fund\":\"CASH\",\"lines\":[]}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertThat(create.statusCode()).isEqualTo(201);
            assertThat(create.headers().firstValue("ETag")).contains(PurchaseService.etag(draft));
            assertThat(create.headers().firstValue("Location"))
                    .contains("/api/v1/stock-receipts/" + id);
            assertThat(
                            JsonMapper.builder()
                                    .build()
                                    .readTree(create.body())
                                    .at("/data/receiptId")
                                    .asText())
                    .isEqualTo(id.toString());
            var download =
                    client.send(
                            inventoryRequest(
                                            "/api/v1/inventory/attachments/" + id,
                                            tenant,
                                            branch,
                                            user)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertThat(download.statusCode()).isEqualTo(200);
            assertThat(download.body()).isEqualTo(image);
            assertThat(download.headers().firstValue("Content-Type")).contains("image/png");
            assertThat(download.headers().firstValue("Cache-Control")).contains("no-store");
            assertThat(download.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        }
    }

    private HttpRequest.Builder inventoryRequest(String path, UUID tenant, UUID branch, UUID user) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("X-Internal-Secret", "test-gateway-only")
                .header("X-Tenant-Id", tenant.toString())
                .header("X-Branch-Id", branch.toString())
                .header("X-User-Id", user.toString())
                .header("X-User-Role", "OWNER");
    }
}
