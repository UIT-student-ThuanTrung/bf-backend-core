package com.bf.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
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
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class IdentityLifecycleOpenApiTest {
    @Value("${local.server.port}") int port;
    @Test void exportsRegistrationProofContractFromActualHandlers() throws Exception {
        try(var client=HttpClient.newHttpClient()) {
            var response=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/v3/api-docs")).GET().build(),HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            var doc=new ObjectMapper().readTree(response.body());
            assertThat(doc.at("/components/schemas/RegisterAccountResponse/properties/registrationProof").isMissingNode()).isFalse();
            var parameters=doc.at("/paths/~1api~1v1~1auth~1registration~1store/post/parameters");
            assertThat(parameters.toString()).contains("X-Registration-Proof");
            var proofHeader=StreamSupport.stream(parameters.spliterator(),false)
                    .filter(p->p.path("name").asText().equals("X-Registration-Proof")).findFirst().orElseThrow();
            assertThat(proofHeader.path("in").asText()).isEqualTo("header");
            assertThat(proofHeader.path("required").asBoolean()).isTrue();
            assertThat(doc.at("/paths/~1api~1v1~1auth~1registration~1store/post/description").asText()).contains("First store only");
            assertThat(doc.at("/paths/~1api~1v1~1auth~1registration~1store/post/responses/201").isMissingNode()).isFalse();
            assertThat(doc.at("/paths/~1api~1v1~1auth~1registration~1account/post/responses/201").isMissingNode()).isFalse();
            assertThat(doc.at("/paths/~1api~1v1~1platform~1auth~12fa~1setup/post/description").asText())
                    .contains("MFA_INITIAL_ENROLL", "explicit bootstrap authorization", "Existing factors cannot be replaced");
            String output=System.getProperty("auth.openapi.output");
            if(output!=null)Files.writeString(Path.of(output),response.body());
        }
    }

    @Test void documentsActualIdentityStatusesCachePolicyRetryHintAndErrorEnvelope() throws Exception {
        try(var client=HttpClient.newHttpClient()) {
            var response=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/v3/api-docs")).GET().build(),HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            JsonNode doc=new ObjectMapper().readTree(response.body());
            Map<String,List<String>> expected=Map.of(
                    "/api/v1/auth/registration/account",List.of("201","400","409","503"),
                    "/api/v1/auth/registration/store",List.of("201","400","401","409","503"),
                    "/api/v1/platform/auth/login",List.of("200","400","401","403","409","429","503"),
                    "/api/v1/platform/auth/2fa/setup",List.of("200","400","401","403","409","429","503"),
                    "/api/v1/platform/auth/2fa/enable",List.of("200","400","401","403","409","429","503"),
                    "/api/v1/platform/auth/verify-2fa",List.of("200","400","401","403","409","429","503"));
            expected.forEach((path,statuses)->{
                JsonNode responses=doc.path("paths").path(path).path("post").path("responses");
                for(String status:statuses) {
                    JsonNode item=responses.path(status);
                    assertThat(item.isMissingNode()).as(path+" response "+status).isFalse();
                    assertThat(item.at("/headers/Cache-Control/schema/type").asText()).isEqualTo("string");
                    assertThat(item.at("/headers/Cache-Control/description").asText()).contains("no-store");
                    if(status.startsWith("4")||status.startsWith("5"))
                        assertThat(item.at("/content/application~1json/schema/$ref").asText()).isEqualTo("#/components/schemas/ApiResponse");
                    if(status.equals("429")) {
                        assertThat(item.at("/headers/Retry-After/schema/type").asText()).isEqualTo("integer");
                        assertThat(item.at("/headers/Retry-After/schema/minimum").asInt()).isEqualTo(1);
                    }
                }
            });
            assertThat(doc.at("/components/schemas/ApiResponse/properties/errors/additionalProperties/type").asText()).isEqualTo("string");
            assertThat(doc.at("/components/schemas/ApiResponse/properties/success/type").asText()).isEqualTo("boolean");
            assertThat(doc.at("/paths/~1api~1v1~1auth~1registration~1store/post/description").asText()).contains("stored receipt","409");
            assertThat(doc.at("/paths/~1api~1v1~1auth~1registration~1account/post/responses/201/content/*~1*/schema/$ref").asText())
                    .isEqualTo("#/components/schemas/ApiResponseRegisterAccountResponse");
        }
    }
}
