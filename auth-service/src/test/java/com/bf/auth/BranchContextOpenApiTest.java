package com.bf.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class BranchContextOpenApiTest {
    @Value("${local.server.port}")
    int port;

    @Test
    void branchOperationsHaveTypedSuccessAndAdmissionErrors() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var response =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create("http://127.0.0.1:" + port + "/v3/api-docs"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            var doc = new ObjectMapper().readTree(response.body());
            var create = doc.path("paths").path("/api/v1/auth/branches").path("post");
            assertThat(create.path("responses").path("201").toString())
                    .contains("#/components/schemas/ApiResponseBranchContextSummary");
            assertThat(create.path("requestBody").toString()).contains("#/components/schemas/CreateBranchRequest");
            for (var route : Map.of("branches", "get", "switch-branch", "post").entrySet()) {
                var operation =
                        doc.path("paths")
                                .path("/api/v1/auth/" + route.getKey())
                                .path(route.getValue());
                var responses = operation.path("responses");
                String dto =
                        route.getKey().equals("branches")
                                ? "BranchContextList"
                                : "BranchContextSelection";
                assertThat(responses.path("200").toString())
                        .contains("#/components/schemas/ApiResponse" + dto);
                for (String status : List.of("401", "403", "503")) {
                    assertThat(responses.path(status).toString())
                            .contains("#/components/schemas/ApiResponse");
                }
            }
            assertThat(
                            doc.path("components")
                                    .path("schemas")
                                    .path("BranchContextSummary")
                                    .path("properties")
                                    .path("timezone")
                                    .path("type")
                                    .asText())
                    .isEqualTo("string");
            assertThat(
                            doc.path("paths")
                                    .path("/api/v1/auth/switch-branch")
                                    .path("post")
                                    .path("responses")
                                    .has("404"))
                    .isTrue();
            assertThat(
                            doc.path("components")
                                    .path("schemas")
                                    .path("BranchContextSelection")
                                    .path("properties")
                                    .has("refreshToken"))
                    .isFalse();
            assertThat(
                            doc.path("components")
                                    .path("schemas")
                                    .path("BranchContextList")
                                    .path("properties")
                                    .path("currentBranchId")
                                    .path("type")
                                    .toString())
                    .contains("string", "null");
        }
    }
}
