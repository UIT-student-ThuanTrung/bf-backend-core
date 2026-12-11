package com.bf.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class PlatformTenantOpenApiTest {
    @Value("${local.server.port}")
    int port;

    static Stream<Arguments> tenantLockOperations() {
        return Stream.of(
                Arguments.of("/api/v1/platform/tenants/{tenantId}/prepare-lock", "post",
                        "TenantLockPreparationResponse", "Tenant is not ACTIVE"),
                Arguments.of("/api/v1/platform/tenants/{tenantId}/status", "put",
                        "TenantPlatformSummaryResponse",
                        "Tenant lock confirmation required or proof invalid"));
    }

    @ParameterizedTest
    @MethodSource("tenantLockOperations")
    void separatesSuccessAndConflictResponseSchemas(
            String path, String method, String dataSchema, String conflictDescription)
            throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v3/api-docs"))
                            .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            JsonNode document = new ObjectMapper().readTree(response.body());
            String output = System.getProperty("auth.openapi.output");
            if (output != null) {
                Files.writeString(Path.of(output), response.body());
            }
            JsonNode responses = document.path("paths").path(path).path(method).path("responses");
            assertThat(responses.path("200").at("/content/*~1*/schema/$ref").asText())
                    .isEqualTo("#/components/schemas/ApiResponse" + dataSchema);
            assertThat(document.path("components").path("schemas").path("ApiResponse" + dataSchema)
                    .at("/properties/data/$ref").asText())
                    .isEqualTo("#/components/schemas/" + dataSchema);
            assertThat(responses.path("409").path("description").asText())
                    .isEqualTo(conflictDescription);
            assertThat(responses.path("409").at("/content/application~1json/schema/$ref").asText())
                    .isEqualTo("#/components/schemas/ApiResponse");
            for (String status : new String[]{"401", "403", "503"}) {
                assertThat(responses.path(status).at("/content/application~1json/schema/$ref").asText())
                        .isEqualTo("#/components/schemas/ApiResponse");
            }
        }
    }
}