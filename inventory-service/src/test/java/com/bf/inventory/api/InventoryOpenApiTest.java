package com.bf.inventory.api;

import com.bf.inventory.repository.InventoryRepository;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
    "spring.flyway.enabled=false", "inventory.internal-secret=test-gateway-only", "inventory.recipe-secret=test-recipe-only"
})
class InventoryOpenApiTest {
    @MockitoBean InventoryRepository repository;
    @MockitoBean com.bf.inventory.repository.StockQueryRepository stockQueries;
    @MockitoBean com.bf.inventory.repository.PurchaseRepository purchases;
    @Value("${local.server.port}") int port;
    @Test void exportsImplementedEndpointsFromRunningApplication() throws Exception {
        try(var client=HttpClient.newHttpClient()) {
            var response=client.send(HttpRequest.newBuilder(URI.create("http://localhost:"+port+"/v3/api-docs")).GET().build(),HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            var doc=JsonMapper.builder().build().readTree(response.body());
            assertThat(doc.at("/paths/~1api~1v1~1ingredients/post").isMissingNode()).isFalse();
            assertThat(doc.at("/paths/~1api~1v1~1ingredients~1{id}~1opening-stock/post").isMissingNode()).isFalse();
            assertThat(doc.at("/paths/~1api~1v1~1stock-balances/get").isMissingNode()).isFalse();
            assertThat(doc.at("/paths/~1api~1v1~1stock-movements~1export/get").isMissingNode()).isFalse();
            assertThat(doc.at("/paths/~1api~1v1~1inventory~1stocktakes/post").isMissingNode()).isFalse();
            assertThat(doc.at("/paths/~1api~1v1~1inventory~1stocktakes~1{id}~1approve/post").isMissingNode()).isFalse();
            assertThat(doc.at("/paths/~1api~1v1~1inventory~1consumption-policies/post/operationId").asText()).isEqualTo("quantityPolicyCreate");
            assertThat(doc.at("/paths/~1api~1v1~1inventory~1consumption-policies~1{id}~1approvals/post/operationId").asText()).isEqualTo("quantityPolicyApprove");
            // Adding stocktake controllers must not rename generated client methods.
            assertThat(doc.at("/paths/~1api~1v1~1ingredients/get/operationId").asText()).isEqualTo("list_1");
            assertThat(doc.at("/paths/~1api~1v1~1ingredients/post/operationId").asText()).isEqualTo("create_2");
            assertThat(doc.at("/paths/~1api~1v1~1inventory~1production-batches/post/operationId").asText()).isEqualTo("create_1");
            assertThat(doc.at("/paths/~1api~1v1~1stock-receipts~1{id}~1quote/get/operationId").asText()).isEqualTo("quote_1");
            assertThat(doc.at("/paths/~1api~1v1~1inventory~1production-batches~1{id}/delete/operationId").asText()).isEqualTo("cancel");
            assertThat(doc.at("/components/schemas/Receipt/properties/unitCost").isMissingNode()).isFalse();
            assertThat(doc.at("/components/schemas/PurchaseReceipt/properties/lines").isMissingNode()).isFalse();
            for(String name:new String[]{"Receipt","PurchaseReceipt","ReceiptSummary","Balance","Movement","Stocktake","Batch","Document","Lot"}) {
                for(String field:new String[]{"tenantId","branchId"})
                    assertThat(doc.at("/components/schemas/"+name+"/properties/"+field+"/format").asText()).as(name+"."+field).isEqualTo("uuid");
            }
            String output=System.getProperty("inventory.openapi.output");
            if(output!=null) Files.writeString(Path.of(output),response.body());
            assertThat(client.send(HttpRequest.newBuilder(URI.create("http://localhost:"+port+"/api/v1/ingredients")).GET().build(),HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
        }
    }
}
