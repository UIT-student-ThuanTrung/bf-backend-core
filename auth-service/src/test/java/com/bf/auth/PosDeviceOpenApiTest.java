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
import java.util.Map;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class PosDeviceOpenApiTest {
    @Value("${local.server.port}")
    int port;

    @Test
    void actualDeviceContractHasUniqueOperationsTypedContextAndValidNullableUnion()
            throws Exception {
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
            for (var entry :
                    Map.of(
                                    "/get",
                                    "posDeviceList",
                                    "/post",
                                    "posDeviceRegister",
                                    "~1current/get",
                                    "posDeviceCurrent",
                                    "~1{deviceId}~1bind/post",
                                    "posDeviceBind",
                                    "~1{deviceId}~1revoke/post",
                                    "posDeviceRevoke")
                            .entrySet()) {
                var operation = doc.at("/paths/~1api~1v1~1auth~1pos-devices" + entry.getKey());
                assertThat(operation.path("operationId").asText()).isEqualTo(entry.getValue());
                assertThat(operation.at("/responses/200/content").isMissingNode()).isFalse();
                assertThat(operation.at("/responses/409").isMissingNode()).isFalse();
                assertThat(operation.path("parameters").toString())
                        .doesNotContain("X-Tenant-Id", "X-Branch-Id", "X-User-Id");
            }
            assertThat(
                            doc.at(
                                            "/components/schemas/PosDeviceContext/properties/device/anyOf/0/$ref")
                                    .asText())
                    .isEqualTo("#/components/schemas/PosDevice");
            assertThat(
                            doc.at(
                                            "/components/schemas/PosDeviceContext/properties/device/anyOf/1/type")
                                    .asText())
                    .isEqualTo("null");
            assertThat(doc.at("/components/schemas/PosDeviceRegistration/properties").toString())
                    .doesNotContain("tenantId", "branchId", "actorId", "role", "deviceId");
        }
    }
}
