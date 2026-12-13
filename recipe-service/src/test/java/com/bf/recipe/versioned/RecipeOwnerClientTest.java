package com.bf.recipe.versioned;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.recipe.client.config.TenantHeaderInterceptor;
import com.bf.recipe.exception.ServiceUnavailableException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

class RecipeOwnerClientTest {
    @Test
    void verifiedOwnerUsesIndependentServiceTransportAndChecksCorrelation() throws Exception {
        assertThat(System.getenv("BF_QA_RUN_ID"))
                .as("owned test-worker loopback fixture identity")
                .matches("[a-f0-9]{32}");
        var json = new ObjectMapper().findAndRegisterModules();
        var tamper = new AtomicBoolean();
        var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        UUID branch = UUID.randomUUID(), product = UUID.randomUUID();
        http.createContext(
                "/owner-context",
                exchange -> {
                    var request = json.readTree(exchange.getRequestBody().readAllBytes());
                    assertThat(exchange.getRequestHeaders().getFirst("Authorization"))
                            .isEqualTo("Bearer " + "R".repeat(43));
                    assertThat(exchange.getRequestHeaders().getFirst("X-User-Id")).isNull();
                    assertThat(exchange.getRequestHeaders().getFirst("X-Internal-Secret")).isNull();
                    var owner =
                            Map.of(
                                    "ownerType",
                                    "PRODUCT_VARIANT",
                                    "ownerId",
                                    id,
                                    "productId",
                                    product,
                                    "active",
                                    true,
                                    "allowedOptionItemIds",
                                    List.of(),
                                    "optionGroups",
                                    List.of());
                    var frame =
                            Map.of(
                                    "schemaVersion",
                                    2,
                                    "requestId",
                                    tamper.get()
                                            ? UUID.randomUUID().toString()
                                            : request.path("requestId").asText(),
                                    "tenantId",
                                    tenant,
                                    "branchId",
                                    branch,
                                    "selectedOptionItemIds",
                                    List.of(),
                                    "owner",
                                    owner);
                    byte[] body = json.writeValueAsBytes(Map.of("success", true, "data", frame));
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
        http.start();
        try {
            configureReference(
                    "http://127.0.0.1:" + http.getAddress().getPort() + "/owner-context", true);
            assertThat(client.verified(tenant, branch, id, List.of()).ownerId()).isEqualTo(id);
            tamper.set(true);
            assertThatThrownBy(() -> client.verified(tenant, branch, id, List.of()))
                    .hasMessage("REFERENCE_METADATA_INVALID");
        } finally {
            http.stop(0);
        }
    }

    @Test
    void verifiedOwnerNeverFallsBackToLegacyEmployeeProfile() {
        assertThatThrownBy(() -> client.verified(tenant, UUID.randomUUID(), id, List.of()))
                .hasMessage("DEPENDENCY_NOT_CONFIGURED");
        configureReference("http://127.0.0.1:1/owner", false);
        assertThatThrownBy(() -> client.verified(tenant, UUID.randomUUID(), id, List.of()))
                .hasMessage("DEPENDENCY_CONFIGURATION_INVALID");
        configureReference("http://127.0.0.1:1/owner", true);
        ReflectionTestUtils.setField(client, "environment", "production");
        assertThatThrownBy(() -> client.verified(tenant, UUID.randomUUID(), id, List.of()))
                .hasMessage("DEPENDENCY_CONFIGURATION_INVALID");
    }

    private void configureReference(String url, boolean qa) {
        ReflectionTestUtils.setField(client, "referenceUrl", url);
        ReflectionTestUtils.setField(client, "referenceCredential", "R".repeat(43));
        ReflectionTestUtils.setField(client, "environment", "isolated-qa");
        ReflectionTestUtils.setField(client, "loopbackQa", qa);
    }

    MockRestServiceServer server;
    RecipeOwnerClient client;
    UUID tenant = UUID.randomUUID(), id = UUID.randomUUID(), user = UUID.randomUUID();

    @BeforeEach
    void setup() {
        TenantContextHolder.setTenantId(tenant);
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(user.toString(), null, List.of()));
        var builder =
                RestClient.builder()
                        .requestInterceptor(new TenantHeaderInterceptor("test-internal-only"));
        server = MockRestServiceServer.bindTo(builder).build();
        client = new RecipeOwnerClient(builder, "http://catalog");
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        TenantContextHolder.clear();
    }

    @Test
    void readsEnvelopeAndPropagatesTenantAndAuthenticatedIdentity() {
        server.expect(
                        requestTo(
                                "http://catalog/api/v1/products/recipe-owners/PRODUCT_VARIANT/"
                                        + id))
                .andExpect(header("X-Tenant-Id", tenant.toString()))
                .andExpect(header("X-User-Id", user.toString()))
                .andExpect(header("X-Internal-Secret", "test-internal-only"))
                .andRespond(
                        withSuccess(
                                "{\"success\":true,\"code\":200,\"data\":{\"ownerType\":\"PRODUCT_VARIANT\",\"ownerId\":\""
                                        + id
                                        + "\",\"active\":true,\"allowedOptionItemIds\":[],\"optionGroups\":[]}}",
                                MediaType.APPLICATION_JSON));
        assertThat(client.get(RecipeOwnerType.PRODUCT_VARIANT, id).ownerId()).isEqualTo(id);
        server.verify();
    }

    @Test
    void publicDisplayLabelsDoNotChangeRecipeOwnerConsumption() {
        UUID group = UUID.randomUUID(), option = UUID.randomUUID();
        String json =
                new ObjectMapper()
                        .valueToTree(
                                Map.of(
                                        "success",
                                        true,
                                        "code", 200, "data",
                                        Map.of(
                                                "ownerType",
                                                "PRODUCT_VARIANT",
                                                "ownerId",
                                                id,
                                                "active",
                                                true,
                                                "allowedOptionItemIds",
                                                List.of(option),
                                                "optionGroups",
                                                List.of(
                                                        Map.of(
                                                                "optionGroupId",
                                                                group,
                                                                "selectionType",
                                                                "SINGLE",
                                                                "minSelect",
                                                                0,
                                                                "maxSelect",
                                                                1,
                                                                "required",
                                                                false,
                                                                "groupCode",
                                                                "TOP",
                                                                "groupName",
                                                                "Toppings",
                                                                "options",
                                                                List.of(
                                                                        Map.of(
                                                                                "optionItemId",
                                                                                option,
                                                                                "topping",
                                                                                true,
                                                                                "itemCode",
                                                                                "PEARL",
                                                                                "itemName",
                                                                                "Pearl")))))))
                        .toString();
        server.expect(anything()).andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
        var owner = client.get(RecipeOwnerType.PRODUCT_VARIANT, id);
        assertThat(owner.optionGroups().getFirst().options().getFirst().optionItemId())
                .isEqualTo(option);
        assertThat(owner.allowedOptionItemIds()).containsExactly(option);
        server.verify();
    }

    @Test
    void foreignOrMissingOwnerDoesNotBecomeAnEmptyRecipe() {
        server.expect(anything()).andRespond(withResourceNotFound());
        assertThatThrownBy(() -> client.get(RecipeOwnerType.PRODUCT_VARIANT, id))
                .isInstanceOf(ResourceNotFoundException.class);
        server.verify();
    }

    @Test
    void refusesInvalidEnvelope() {
        server.expect(anything())
                .andRespond(
                        withSuccess(
                                "{\"success\":true,\"data\":null}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.get(RecipeOwnerType.PRODUCT_VARIANT, id))
                .isInstanceOf(ServiceUnavailableException.class);
        server.verify();
    }

    @Test
    void dependencyFailureIsReportedAsUnavailable() {
        server.expect(anything()).andRespond(withServerError());
        assertThatThrownBy(() -> client.get(RecipeOwnerType.PRODUCT_VARIANT, id))
                .isInstanceOf(ServiceUnavailableException.class);
        server.verify();
    }

    @Test
    void missingGroupMetadataRequiresCatalogUpgrade() {
        server.expect(anything())
                .andRespond(
                        withSuccess(
                                "{\"success\":true,\"data\":{\"ownerType\":\"PRODUCT_VARIANT\",\"ownerId\":\""
                                        + id
                                        + "\",\"active\":true,\"allowedOptionItemIds\":[]}}",
                                MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.get(RecipeOwnerType.PRODUCT_VARIANT, id))
                .isInstanceOf(ServiceUnavailableException.class);
        server.verify();
    }
}
