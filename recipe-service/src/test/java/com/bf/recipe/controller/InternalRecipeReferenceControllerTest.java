package com.bf.recipe.controller;

import com.bf.recipe.versioned.Recipe;
import com.bf.recipe.versioned.RecipeOwnerType;
import com.bf.recipe.versioned.VersionedRecipeRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InternalRecipeReferenceControllerTest {

    private final UUID tenantId = UUID.randomUUID();
    private final UUID variantId = UUID.randomUUID();
    private final UUID optionId = UUID.randomUUID();

    @Test
    void returnsReferenceSetSuccessfully() throws Exception {
        var recipeRepo = mock(VersionedRecipeRepository.class);

        UUID recipeId = UUID.randomUUID();
        var recipe = new Recipe();
        recipe.setRecipeId(recipeId);
        recipe.setOwnerType(RecipeOwnerType.PRODUCT_VARIANT);
        recipe.setOwnerId(variantId);
        recipe.setVersion(2);
        recipe.setStatus("ACTIVE");
        recipe.setEffectiveFrom(Instant.now().minusSeconds(3600));

        when(recipeRepo.findFirstByTenantIdAndOwnerTypeAndOwnerIdAndStatusAndEffectiveFromLessThanEqualOrderByEffectiveFromDescVersionDesc(
                eq(tenantId), eq(RecipeOwnerType.PRODUCT_VARIANT), eq(variantId), eq("ACTIVE"), any()
        )).thenReturn(Optional.of(recipe));

        var controller = new InternalRecipeReferenceController(recipeRepo);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        String body = String.format("{\"variantId\":\"%s\",\"optionItemIds\":[\"%s\"]}", variantId, optionId);

        mvc.perform(post("/internal/recipes/reference-set")
                        .header("X-Tenant-Id", tenantId)
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.recipes[0].recipeId").value(recipeId.toString()))
                .andExpect(jsonPath("$.data.recipes[0].ownerType").value("PRODUCT_VARIANT"))
                .andExpect(jsonPath("$.data.recipes[0].version").value(2));

        verify(recipeRepo).findFirstByTenantIdAndOwnerTypeAndOwnerIdAndStatusAndEffectiveFromLessThanEqualOrderByEffectiveFromDescVersionDesc(
                eq(tenantId), eq(RecipeOwnerType.PRODUCT_VARIANT), eq(variantId), eq("ACTIVE"), any()
        );
    }
}
