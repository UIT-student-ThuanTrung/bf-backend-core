package com.bf.table.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class TableOpenApiTest {
    @Value("${local.server.port}") int port;

    @Test void exportsRuntimeContractWithTenantAndBranchScope() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v3/api-docs"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            var doc = JsonMapper.builder().build().readTree(response.body());
            assertThat(doc.at("/paths/~1api~1v1~1tables~1overview/get").isMissingNode()).isFalse();
            assertThat(doc.at("/paths/~1internal~1v1~1tables~1{id}~1sync-status/put").isMissingNode()).isFalse();
            for (String name : new String[]{"DiningTableResponse", "AreaResponse", "TableOverviewResponse"}) {
                for (String field : new String[]{"tenantId", "branchId"}) {
                    assertThat(doc.at("/components/schemas/" + name + "/properties/" + field + "/format").asText())
                            .as(name + "." + field).isEqualTo("uuid");
                }
            }
            String output = System.getProperty("table.openapi.output");
            if (output != null) Files.writeString(Path.of(output), response.body());
        }
    }
}
