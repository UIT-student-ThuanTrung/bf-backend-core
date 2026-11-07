package com.bf.recipe;

import org.springframework.test.context.ActiveProfiles;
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

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class RecipeOpenApiTest {
    @Value("${local.server.port}") int port;
    @Test void exportsImplementedEndpointsFromRunningApplication() throws Exception {
        try(var client=HttpClient.newHttpClient()) {
            var response=client.send(HttpRequest.newBuilder(URI.create("http://localhost:"+port+"/v3/api-docs")).GET().build(),HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            var doc=JsonMapper.builder().build().readTree(response.body());
            assertThat(doc.at("/paths/~1api~1v1~1recipes~1products~1{productId}").isMissingNode()).isFalse();
            assertThat(doc.at("/paths/~1api~1v1~1recipes~1products~1{productId}~1deductions").isMissingNode()).isFalse();
            assertThat(doc.path("components").path("schemas").isEmpty()).isFalse();
            assertThat(doc.at("/paths/~1api~1v1~1recipes~1owners~1{ownerType}~1{ownerId}~1versions/post").isMissingNode()).isFalse();
            assertThat(doc.at("/paths/~1api~1v1~1recipes~1variants~1{variantId}~1deductions/get").isMissingNode()).isFalse();
            String output=System.getProperty("recipe.openapi.output");
            if(output!=null) Files.writeString(Path.of(output),response.body());
        }
    }
}
