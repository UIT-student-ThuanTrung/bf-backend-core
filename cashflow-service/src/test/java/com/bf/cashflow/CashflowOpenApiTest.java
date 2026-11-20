package com.bf.cashflow;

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
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration","spring.flyway.enabled=false","cashflow.inventory-secret=test-cashflow-export-only"})
class CashflowOpenApiTest {
    @MockitoBean ReceiptExpenseService service;
    @MockitoBean CashShiftService shiftService;
    @Value("${local.server.port}") int port;
    @Test void exportsActualCashflowConsumerContract()throws Exception{
        try(var client=HttpClient.newHttpClient()){
            var response=client.send(HttpRequest.newBuilder(URI.create("http://localhost:"+port+"/v3/api-docs")).GET().build(),HttpResponse.BodyHandlers.ofString());assertThat(response.statusCode()).isEqualTo(200);
            var doc=tools.jackson.databind.json.JsonMapper.builder().build().readTree(response.body());assertThat(doc.at("/paths/~1internal~1receipt-expenses/post").isMissingNode()).isFalse();
            String output=System.getProperty("cashflow.openapi.output");if(output!=null)Files.writeString(Path.of(output),response.body());
        }
    }
}
