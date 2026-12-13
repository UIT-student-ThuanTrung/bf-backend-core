package com.bf.catalog;

import static org.assertj.core.api.Assertions.assertThat;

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

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class CatalogOpenApiTest {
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
            assertThat(doc.at("/paths/~1api~1v1~1categories").isMissingNode()).isFalse();
            assertThat(doc.at("/paths/~1api~1v1~1products").isMissingNode()).isFalse();
            assertThat(doc.path("components").path("schemas").isEmpty()).isFalse();
            assertThat(
                            doc.at(
                                            "/paths/~1api~1v1~1products~1recipe-owners~1{ownerType}~1{ownerId}/get")
                                    .isMissingNode())
                    .isFalse();
            assertThat(
                            doc.at("/paths/~1internal~1catalog~1v1~1recipe-owner-evidence/post")
                                    .isMissingNode())
                    .isFalse();
            assertThat(
                            doc.at(
                                            "/paths/~1internal~1catalog~1v1~1recipe-owner-evidence~1{evidenceId}~1binding-claims/post")
                                    .isMissingNode())
                    .isFalse();
            assertThat(
                            doc.at(
                                            "/components/schemas/CatalogEvidenceCaptureRequest/properties/requestId/format")
                                    .asText())
                    .isEqualTo("uuid");
            assertThat(
                            doc.at(
                                            "/paths/~1api~1v1~1products~1recipe-owners~1{ownerType}~1{ownerId}/get/operationId")
                                    .asText())
                    .isEqualTo("get");
            assertThat(
                            doc.at(
                                            "/paths/~1internal~1catalog~1v1~1recipe-owner-evidence~1{evidenceId}/get/operationId")
                                    .asText())
                    .isEqualTo("catalogEvidenceGet");
            assertThat(
                            doc.at(
                                            "/components/schemas/OptionGroupDefinition/properties/groupName/type")
                                    .asText())
                    .isEqualTo("string");
            assertThat(
                            doc.at("/components/schemas/OptionDefinition/properties/itemName/type")
                                    .asText())
                    .isEqualTo("string");
            String output = System.getProperty("catalog.openapi.output");
            if (output != null) {
                Files.writeString(Path.of(output), response.body());
            }
        }
    }
}
