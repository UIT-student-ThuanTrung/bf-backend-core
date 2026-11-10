package com.bf.recipe.versioned;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.recipe.exception.ServiceUnavailableException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.client.*;
import java.util.*;

@Component
public class RecipeOwnerClient {
    private final RestClient client;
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
