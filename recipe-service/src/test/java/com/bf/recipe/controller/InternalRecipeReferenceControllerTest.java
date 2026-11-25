package com.bf.recipe.controller;

import com.bf.recipe.reference.RecipeReferenceService;
import com.bf.recipe.reference.RecipeReferenceService.Capture;
import com.bf.recipe.reference.RecipeReferenceService.Reference;
import com.bf.recipe.reference.RecipeReferenceService.ReferenceFailure;
import com.bf.recipe.reference.RecipeReferenceService.ReferenceSet;
import com.bf.recipe.security.RecipeReferenceSecurity.ServicePrincipal;
import com.bf.recipe.versioned.RecipeOwnerType;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InternalRecipeReferenceControllerTest {
    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();
    private final UUID variantId = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();
    private final RecipeReferenceService service = mock(RecipeReferenceService.class);

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test
    void missingBaseMustNeverReturnFabricatedSuccess() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new InternalRecipeReferenceController(service)).build();
        mvc.perform(post("/internal/recipes/reference-set").header("X-Tenant-Id", tenantId)
                        .contentType("application/json").content("{\"variantId\":\"" + variantId + "\",\"optionItemIds\":[]}"))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.errors.errorCode").value("RECIPE_REFERENCE_PROFILE_RETIRED"));
        verifyNoInteractions(service);
    }

    @Test
    void returnsReferenceSetSuccessfully() throws Exception {
        UUID recipeId = UUID.randomUUID();
        authenticate();
        var capture = new Capture(2, requestId, tenantId, branchId, variantId, List.of(), List.of(),
                Instant.now(), "COMPLETE", List.of());
        when(service.resolve(any(), any())).thenReturn(new ReferenceSet(
                List.of(new Reference(recipeId, RecipeOwnerType.PRODUCT_VARIANT, variantId, 2)), capture));
        var mvc = MockMvcBuilders.standaloneSetup(new InternalRecipeReferenceController(service)).build();
        mvc.perform(post("/internal/recipes/v2/reference-set").contentType("application/json").content(body()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.recipes[0].recipeId").value(recipeId.toString()))
                .andExpect(jsonPath("$.data.recipes[0].ownerType").value("PRODUCT_VARIANT"))
                .andExpect(jsonPath("$.data.recipes[0].version").value(2))
                .andExpect(jsonPath("$.data.capture.status").value("COMPLETE"));
        verify(service).resolve(any(), any());
    }

    @Test
    void unavailableDoesNotBecomeIncompleteSuccess() throws Exception {
        authenticate();
        when(service.resolve(any(), any())).thenThrow(new ReferenceFailure(503, "RECIPE_REFERENCE_UNAVAILABLE"));
        var mvc = MockMvcBuilders.standaloneSetup(new InternalRecipeReferenceController(service)).build();
        mvc.perform(post("/internal/recipes/v2/reference-set").contentType("application/json").content(body()))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errors.errorCode").value("RECIPE_REFERENCE_UNAVAILABLE"));
    }

    private void authenticate() {
        var principal = new ServicePrincipal("order-service", tenantId, branchId, "test-grant", Set.of("RECIPE_ORDER_REFERENCE_READ"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }
    private String body() throws Exception {
        return new ObjectMapper().writeValueAsString(Map.of("schemaVersion", 2, "requestId", requestId,
                "tenantId", tenantId, "branchId", branchId, "variantId", variantId, "optionItemIds", List.of()));
    }
}
