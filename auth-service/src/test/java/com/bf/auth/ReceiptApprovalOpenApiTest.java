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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ReceiptApprovalOpenApiTest {
    @Value("${local.server.port}")
    int port;

    @Test
    void exportsApprovalContractFromActualHandler() throws Exception {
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
            var paths = doc.path("paths");
            var requestRef =
                    paths.path("/api/v1/auth/receipt-approvals")
                            .path("post")
                            .path("requestBody")
                            .path("content")
                            .path("application/json")
                            .path("schema")
                            .path("$ref")
                            .asText();
            assertThat(requestRef).isEqualTo("#/components/schemas/ReceiptApprovalRequest");
            var requestSchema = doc.path("components").path("schemas").path("ReceiptApprovalRequest");
            var fields = new HashSet<String>();
            requestSchema.path("properties").fieldNames().forEachRemaining(fields::add);
            assertThat(fields)
                    .containsExactlyInAnyOrder(
                            "approverId", "pin", "targetId", "actionType", "fingerprint", "reason");
            var required = new HashSet<String>();
            requestSchema.path("required").forEach(field -> required.add(field.asText()));
            assertThat(required).containsExactlyInAnyOrderElementsOf(fields);
            assertThat(requestSchema.path("properties").path("pin").path("pattern").asText())
                    .isEqualTo("[0-9]{4}");

            assertThat(
                            paths.path("/api/v1/auth/receipt-approvals")
                                    .path("post")
                                    .path("responses")
                                    .path("200")
                                    .toString())
                    .contains("ApiResponseApproval");
            assertThat(
                            paths.path("/api/v1/auth/receipt-approvals/pin")
                                    .path("put")
                                    .path("responses")
                                    .path("200")
                                    .toString())
                    .contains("ApiResponseVoid");
            var lookup = paths.path("/api/v1/auth/receipt-approvals/approvers").path("get");
            assertThat(lookup.path("responses").path("200").toString())
                    .contains("ApiResponseReceiptApproverPage");
            for (String code : new String[] {"401", "403", "503"}) {
                assertThat(lookup.path("responses").has(code)).isTrue();
            }
            assertThat(
                            paths.path("/api/v1/auth/receipt-approvals")
                                    .path("post")
                                    .path("responses")
                                    .has("429"))
                    .isTrue();
            assertThat(
                            doc.path("components")
                                    .path("schemas")
                                    .path("ReceiptApprover")
                                    .path("properties")
                                    .size())
                    .isEqualTo(3);
            String output = System.getProperty("auth.openapi.output");
            if (output != null) {
                Files.writeString(Path.of(output), response.body());
            }
        }
    }
}
