package com.bf.auth;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ReceiptApprovalOpenApiTest {
    @Value("${local.server.port}") int port;
    @Test void exportsApprovalContractFromActualHandler()throws Exception{
        try(var client=HttpClient.newHttpClient()){
            var response=client.send(HttpRequest.newBuilder(URI.create("http://localhost:"+port+"/v3/api-docs")).GET().build(),HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            var doc=new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.body());
            assertThat(doc.at("/paths/~1api~1v1~1auth~1receipt-approvals/post").isMissingNode()).isFalse();
            String output=System.getProperty("auth.openapi.output");if(output!=null)Files.writeString(Path.of(output),response.body());
        }
    }
}
