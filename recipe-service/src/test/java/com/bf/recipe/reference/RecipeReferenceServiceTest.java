package com.bf.recipe.reference;

import com.bf.recipe.reference.RecipeReferenceService.ReferenceFailure;
import com.bf.recipe.reference.RecipeReferenceService.Request;
import com.bf.recipe.security.RecipeReferenceSecurity.ServicePrincipal;
import com.bf.recipe.uom.UnitConversionEngine;
import com.bf.recipe.versioned.Recipe;
import com.bf.recipe.versioned.RecipeApi.OptionGroupPolicy;
import com.bf.recipe.versioned.RecipeApi.OptionImpact;
import com.bf.recipe.versioned.RecipeApi.OptionAction;
import com.bf.recipe.versioned.RecipeApi.OptionRule;
import com.bf.recipe.versioned.RecipeApi.QuantityReplacement;
import com.bf.recipe.versioned.RecipeLine;
import com.bf.recipe.versioned.RecipeLineRepository;
import com.bf.recipe.versioned.RecipeOptionConfigurationRepository;
import com.bf.recipe.versioned.RecipeOptionService;
import com.bf.recipe.versioned.RecipeOwnerClient;
import com.bf.recipe.versioned.RecipeOwnerType;
import com.bf.recipe.versioned.VersionedRecipeRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RecipeReferenceServiceTest {
    final UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID(), variant = UUID.randomUUID();
    final UUID product = UUID.randomUUID(), group = UUID.randomUUID(), normal = UUID.randomUUID(), topping = UUID.randomUUID();
    final RecipeOwnerClient catalog = mock(RecipeOwnerClient.class);
    final VersionedRecipeRepository recipes = mock(VersionedRecipeRepository.class);
    final RecipeLineRepository lines = mock(RecipeLineRepository.class);
    final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    final RecipeOptionService options = spy(new RecipeOptionService(mock(RecipeOptionConfigurationRepository.class),
            mock(UnitConversionEngine.class), new ObjectMapper().findAndRegisterModules()));
    final RecipeReferenceService service = new RecipeReferenceService(catalog, recipes, lines, options, transactions);
    final ServicePrincipal principal = new ServicePrincipal("order-service", tenant, branch, "qa", Set.of("RECIPE_ORDER_REFERENCE_READ"));
    RecipeOwnerClient.Owner owner;

    @BeforeEach void setup() {
        owner = new RecipeOwnerClient.Owner(RecipeOwnerType.PRODUCT_VARIANT, variant, product, true, List.of(topping),
                List.of(new RecipeOwnerClient.OptionGroup(group, "MULTI", 0, 2, false,
                        List.of(new RecipeOwnerClient.Option(normal, false), new RecipeOwnerClient.Option(topping, true)))));
        when(catalog.verified(eq(tenant), eq(branch), eq(variant), any())).thenReturn(owner);
        when(transactions.getTransaction(any())).thenAnswer(call -> {
            TransactionDefinition definition = call.getArgument(0);
            assertThat(definition.isReadOnly()).isTrue();
            assertThat(definition.getIsolationLevel()).isEqualTo(TransactionDefinition.ISOLATION_REPEATABLE_READ);
            return new SimpleTransactionStatus();
        });
    }

    @Test void missingBaseIsExplicitWithoutIdentityOrVersion() {
        var result = service.resolve(request(List.of()), principal);
        assertThat(result.recipes()).isEmpty();
        assertThat(result.capture().status()).isEqualTo("INCOMPLETE");
        assertThat(result.capture().problems()).containsExactly(new RecipeReferenceService.Problem(
                "MISSING_EFFECTIVE_FORMULA", RecipeOwnerType.PRODUCT_VARIANT, variant));
    }
    @Test void missingToppingCannotBeOmittedFromCompleteness() {
        publishedBase(List.of(new OptionGroupPolicy(group, OptionImpact.DISPLAY_ONLY, List.of())));
        var result = service.resolve(request(List.of(topping)), principal);
        assertThat(result.recipes()).hasSize(1);
        assertThat(result.capture().status()).isEqualTo("INCOMPLETE");
        assertThat(result.capture().problems()).extracting(RecipeReferenceService.Problem::ownerId).containsExactly(topping);
    }
    @Test void displayOnlyNormalOptionNeedsNoIndependentRecipe() {
        var base = publishedBase(List.of(new OptionGroupPolicy(group, OptionImpact.DISPLAY_ONLY, List.of())));
        var result = service.resolve(request(List.of(normal)), principal);
        assertThat(result.capture().status()).isEqualTo("COMPLETE");
        assertThat(result.recipes()).extracting(RecipeReferenceService.Reference::recipeId).containsExactly(base.getRecipeId());
        verify(recipes, never()).findFirstByTenantIdAndOwnerTypeAndOwnerIdAndStatusAndEffectiveFromLessThanEqualOrderByEffectiveFromDescVersionDesc(
                any(), eq(RecipeOwnerType.OPTION_ITEM), eq(normal), any(), any());
    }
    @Test void absentNormalConfigurationIsNotNoChange() {
        publishedBase(List.of());
        var result = service.resolve(request(List.of(normal)), principal);
        assertThat(result.capture().status()).isEqualTo("INCOMPLETE");
        assertThat(result.capture().problems()).containsExactly(new RecipeReferenceService.Problem(
                "MISSING_OPTION_CONFIGURATION", RecipeOwnerType.OPTION_ITEM, normal));
    }
    @Test void invalidSelectionFailsBeforeRecipeRead() {
        assertThatThrownBy(() -> service.resolve(request(List.of(UUID.randomUUID())), principal))
                .isInstanceOf(ReferenceFailure.class).hasMessage("INVALID_REFERENCE_SELECTION");
        verifyNoInteractions(recipes);
    }
    @Test void scopeIsVerifiedBeforeOwnerCall() {
        var request = new Request(2, UUID.randomUUID(), tenant, UUID.randomUUID(), variant, List.of());
        assertThatThrownBy(() -> service.resolve(request, principal)).hasMessage("SERVICE_SCOPE_FORBIDDEN");
        verifyNoInteractions(catalog, recipes);
    }
    @Test void corruptPublishedVersionNeverBecomesMissing() {
        var base = publishedBase(List.of());
        base.setVersion(0);
        assertThatThrownBy(() -> service.resolve(request(List.of()), principal)).hasMessage("REFERENCE_METADATA_INVALID");
    }
    @Test void corruptReplacementPrecisionNeverCertifiesCompleteMetadata() {
        var base = publishedBase(List.of());
        var ingredient = lines.findByTenantIdAndRecipeIdOrderByIngredientId(tenant, base.getRecipeId()).getFirst().getIngredientId();
        var policy = new OptionGroupPolicy(group, OptionImpact.ADJUSTS_BASE, List.of(new OptionRule(normal,
                OptionAction.SET_QUANTITIES, List.of(new QuantityReplacement(ingredient, new BigDecimal("0.0001"), "g")))));
        doReturn(new RecipeOptionService.Snapshot(owner.optionGroups(), List.of(policy))).when(options).load(tenant, base.getRecipeId());
        assertThatThrownBy(() -> service.resolve(request(List.of(normal)), principal)).hasMessage("REFERENCE_METADATA_INVALID");
    }
    @Test void dependencyFailureNeverBecomesIncomplete() {
        when(catalog.verified(any(), any(), any(), any())).thenThrow(new ReferenceFailure(503, "RECIPE_REFERENCE_UNAVAILABLE"));
        assertThatThrownBy(() -> service.resolve(request(List.of()), principal)).hasMessage("RECIPE_REFERENCE_UNAVAILABLE");
        verifyNoInteractions(recipes);
    }

    @Test void capturedInstantIsSharedByBaseAndSelectedTopping() {
        var base = publishedBase(List.of(new OptionGroupPolicy(group, OptionImpact.DISPLAY_ONLY, List.of())));
        var selectedTopping = publishedRecipe(RecipeOwnerType.OPTION_ITEM, topping);

        var result = service.resolve(request(List.of(topping)), principal);

        assertThat(result.capture().status()).isEqualTo("COMPLETE");
        assertThat(result.recipes()).extracting(RecipeReferenceService.Reference::recipeId)
                .containsExactlyInAnyOrder(base.getRecipeId(), selectedTopping.getRecipeId());
        var captured = ArgumentCaptor.forClass(Instant.class);
        verify(recipes, times(2)).findFirstByTenantIdAndOwnerTypeAndOwnerIdAndStatusAndEffectiveFromLessThanEqualOrderByEffectiveFromDescVersionDesc(
                eq(tenant), any(), any(), eq("ACTIVE"), captured.capture());
        assertThat(captured.getAllValues()).containsExactly(result.capture().resolvedAt(), result.capture().resolvedAt());
        verify(recipes).findFirstByTenantIdAndOwnerTypeAndOwnerIdAndStatusAndEffectiveFromLessThanEqualOrderByEffectiveFromDescVersionDesc(
                tenant, RecipeOwnerType.PRODUCT_VARIANT, variant, "ACTIVE", result.capture().resolvedAt());
        verify(recipes).findFirstByTenantIdAndOwnerTypeAndOwnerIdAndStatusAndEffectiveFromLessThanEqualOrderByEffectiveFromDescVersionDesc(
                tenant, RecipeOwnerType.OPTION_ITEM, topping, "ACTIVE", result.capture().resolvedAt());
    }

    @Test void exactEffectivityBoundaryIsAcceptedAndFutureRowIsRejected() {
        var base = publishedBase(List.of());
        when(recipes.findFirstByTenantIdAndOwnerTypeAndOwnerIdAndStatusAndEffectiveFromLessThanEqualOrderByEffectiveFromDescVersionDesc(
                eq(tenant), eq(RecipeOwnerType.PRODUCT_VARIANT), eq(variant), eq("ACTIVE"), any()))
                .thenAnswer(call -> {
                    base.setEffectiveFrom(call.getArgument(4, Instant.class));
                    return Optional.of(base);
                });

        var result = service.resolve(request(List.of()), principal);

        assertThat(result.capture().status()).isEqualTo("COMPLETE");
        assertThat(result.recipes()).extracting(RecipeReferenceService.Reference::recipeId).containsExactly(base.getRecipeId());
        assertThat(base.getEffectiveFrom()).isEqualTo(result.capture().resolvedAt());

        when(recipes.findFirstByTenantIdAndOwnerTypeAndOwnerIdAndStatusAndEffectiveFromLessThanEqualOrderByEffectiveFromDescVersionDesc(
                eq(tenant), eq(RecipeOwnerType.PRODUCT_VARIANT), eq(variant), eq("ACTIVE"), any()))
                .thenAnswer(call -> {
                    base.setEffectiveFrom(call.getArgument(4, Instant.class).plusNanos(1));
                    return Optional.of(base);
                });
        assertThatThrownBy(() -> service.resolve(request(List.of()), principal))
                .isInstanceOf(ReferenceFailure.class).hasMessage("REFERENCE_METADATA_INVALID");
    }

    private Request request(List<UUID> selected) { return new Request(2, UUID.randomUUID(), tenant, branch, variant, selected); }
    private Recipe publishedBase(List<OptionGroupPolicy> policies) {
        var recipe = publishedRecipe(RecipeOwnerType.PRODUCT_VARIANT, variant);
        doReturn(new RecipeOptionService.Snapshot(owner.optionGroups(), policies)).when(options).load(tenant, recipe.getRecipeId());
        return recipe;
    }

    private Recipe publishedRecipe(RecipeOwnerType type, UUID ownerId) {
        var recipe = new Recipe();
        recipe.setTenantId(tenant); recipe.setRecipeId(UUID.randomUUID()); recipe.setOwnerType(type);
        recipe.setOwnerId(ownerId); recipe.setVersion(2); recipe.setStatus("ACTIVE"); recipe.setEffectiveFrom(Instant.EPOCH);
        when(recipes.findFirstByTenantIdAndOwnerTypeAndOwnerIdAndStatusAndEffectiveFromLessThanEqualOrderByEffectiveFromDescVersionDesc(
                eq(tenant), eq(type), eq(ownerId), eq("ACTIVE"), any())).thenReturn(Optional.of(recipe));
        var line = new RecipeLine(); line.setTenantId(tenant); line.setRecipeId(recipe.getRecipeId());
        line.setIngredientId(UUID.randomUUID()); line.setQuantity(BigDecimal.ONE); line.setUnit("g"); line.setStockUnit("g");
        line.setConversionFactor(BigDecimal.ONE); line.setWastePct(BigDecimal.ZERO);
        when(lines.findByTenantIdAndRecipeIdOrderByIngredientId(tenant, recipe.getRecipeId())).thenReturn(List.of(line));
        return recipe;
    }
}
