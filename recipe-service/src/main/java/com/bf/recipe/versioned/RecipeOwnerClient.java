package com.bf.recipe.versioned;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.recipe.exception.ServiceUnavailableException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import com.bf.recipe.reference.RecipeReferenceService.ReferenceFailure;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class RecipeOwnerClient {
    private final RestClient client;
    @Value("${recipe.references.catalog-owner-context-url:}")
    private String referenceUrl = "";
    @Value("${recipe.references.catalog-service-credential:}")
    private String referenceCredential = "";
    @Value("${bf.service-trust.environment:}")
    private String environment = "";
    @Value("${bf.service-trust.allow-loopback-http:false}")
    private boolean loopbackQa;
    private final ObjectMapper referenceJson = new ObjectMapper().findAndRegisterModules();
    public RecipeOwnerClient(RestClient.Builder builder, @Value("${services.catalog.url:http://localhost:8081}") String url) {
        client = builder.clone().baseUrl(url).build();
    }
    public record Owner(RecipeOwnerType ownerType, UUID ownerId, UUID productId,
            boolean active, List<UUID> allowedOptionItemIds, List<OptionGroup> optionGroups) {
        public Owner(RecipeOwnerType ownerType, UUID ownerId, UUID productId, boolean active, List<UUID> toppingIds) {
            this(ownerType, ownerId, productId, active, toppingIds, List.of());
        }
    }
    public record Option(UUID optionItemId, boolean topping) {}
    public record OptionGroup(UUID optionGroupId, String selectionType, int minSelect, int maxSelect,
            boolean required, List<Option> options) {}

    public record VerifiedContext(int schemaVersion, UUID requestId, UUID tenantId, UUID branchId,
                                  List<UUID> selectedOptionItemIds, Owner owner) {}

    /** Independent service transport: never inherits the legacy employee/header interceptor. */
    public Owner verified(UUID tenant, UUID branch, UUID variant, List<UUID> selected) {
        if (referenceUrl.isBlank() || !referenceCredential.matches("[A-Za-z0-9_-]{43}")) {
            throw new ReferenceFailure(503, "DEPENDENCY_NOT_CONFIGURED");
        }
        URI uri;
        try {
            uri = URI.create(referenceUrl);
            boolean qa = loopbackQa && "isolated-qa".equals(environment)
                    && System.getenv("BF_QA_RUN_ID") != null && System.getenv("BF_QA_RUN_ID").matches("[a-f0-9]{32}")
                    && List.of("127.0.0.1", "localhost", "::1", "[::1]").contains(uri.getHost());
            if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null
                    || !("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()) && qa)) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException invalid) {
            throw new ReferenceFailure(503, "DEPENDENCY_CONFIGURATION_INVALID");
        }
        UUID requestId = UUID.randomUUID();
        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500))
                .followRedirects(HttpClient.Redirect.NEVER).build()) {
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofMillis(1200))
                    .header("Content-Type", "application/json").header("Authorization", "Bearer " + referenceCredential)
                    .header("X-Tenant-Id", tenant.toString()).header("X-Branch-Id", branch.toString())
                    .POST(HttpRequest.BodyPublishers.ofString(referenceJson.writeValueAsString(Map.of(
                            "schemaVersion", 2, "requestId", requestId, "tenantId", tenant, "branchId", branch,
                            "variantId", variant, "optionItemIds", selected)))).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                if (response.statusCode() == 401 || response.statusCode() == 403) {
                    throw new ReferenceFailure(response.statusCode(), "SERVICE_AUTHORIZATION_REJECTED");
                }
                if (response.statusCode() == 400 || response.statusCode() == 404) {
                    throw new ReferenceFailure(response.statusCode(), response.statusCode() == 404
                            ? "REFERENCE_OWNER_NOT_FOUND" : "INVALID_REFERENCE_SELECTION");
                }
                if (response.statusCode() == 503) {
                    try {
                        String code = referenceJson.readTree(response.body()).path("errors").path("errorCode").asText();
                        if (List.of("REFERENCE_METADATA_INVALID", "SERVICE_TRUST_UNAVAILABLE").contains(code))
                            throw new ReferenceFailure(503, code);
                    } catch (JsonProcessingException invalidErrorEnvelope) {
                        // A dependency error body is not an authoritative missing-formula result.
                    }
                }
                throw new ReferenceFailure(503, "RECIPE_REFERENCE_UNAVAILABLE");
            }
            var envelope = referenceJson.readTree(response.body());
            if (!envelope.path("success").asBoolean() || !envelope.path("data").isObject()) {
                throw new ReferenceFailure(503, "REFERENCE_METADATA_INVALID");
            }
            var frame = referenceJson.treeToValue(envelope.path("data"), VerifiedContext.class);
            var owner = frame.owner();
            if (frame.schemaVersion() != 2 || !requestId.equals(frame.requestId()) || !tenant.equals(frame.tenantId())
                    || !branch.equals(frame.branchId()) || frame.selectedOptionItemIds() == null
                    || frame.selectedOptionItemIds().size() != selected.size()
                    || !new HashSet<>(selected).equals(new HashSet<>(frame.selectedOptionItemIds()))
                    || owner == null || owner.ownerType() != RecipeOwnerType.PRODUCT_VARIANT
                    || !variant.equals(owner.ownerId()) || owner.productId() == null
                    || owner.allowedOptionItemIds() == null || owner.optionGroups() == null) {
                throw new ReferenceFailure(503, "REFERENCE_METADATA_INVALID");
            }
            return owner;
        } catch (ReferenceFailure failure) {
            throw failure;
        } catch (JsonProcessingException invalidResponse) {
            throw new ReferenceFailure(503, "REFERENCE_METADATA_INVALID");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ReferenceFailure(503, "RECIPE_REFERENCE_UNAVAILABLE");
        } catch (Exception invalidOrUnavailable) {
            throw new ReferenceFailure(503, "RECIPE_REFERENCE_UNAVAILABLE");
        }
    }
    public Owner get(RecipeOwnerType type, UUID id) {
        try {
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication == null || !authentication.isAuthenticated())
                throw new ServiceUnavailableException("Authenticated identity required for Catalog");
            var response = client.get().uri("/api/v1/products/recipe-owners/{type}/{id}", type, id)
                    .header("X-User-Id", authentication.getName()).retrieve()
                    .body(new ParameterizedTypeReference<ApiResponse<Owner>>() {});
            if (response == null || !response.success() || response.data() == null
                    || response.data().ownerType() != type || !id.equals(response.data().ownerId())
                    || response.data().allowedOptionItemIds() == null || response.data().optionGroups() == null) {
                throw new ServiceUnavailableException("Invalid Catalog recipe owner response");
            }
            return response.data();
        } catch (HttpClientErrorException.NotFound ex) {
            throw new ResourceNotFoundException("Size/Topping không tồn tại");
        } catch (RestClientException ex) {
            throw new ServiceUnavailableException("Catalog hiện không khả dụng", ex);
        }
    }
}
