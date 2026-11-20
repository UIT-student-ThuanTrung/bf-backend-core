package com.bf.recipe.consumption;

import com.bf.recipe.uom.impl.DefaultUnitConversionEngine;
import com.bf.recipe.versioned.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.bf.recipe.consumption.RecipeReferenceAssembler.*;
import static com.bf.recipe.consumption.ReferenceFailure.Code.*;
import static com.bf.recipe.consumption.ConsumptionQuantityCalculator.IngredientKind;
import static com.bf.recipe.versioned.RecipeApi.*;
import static com.bf.recipe.versioned.RecipeOwnerClient.*;
import static org.assertj.core.api.Assertions.*;

/** Component fixtures only: these owner frames are not evidence from a live Catalog authority. */
class RecipeReferenceAssemblerTest {
    static UUID id(long n) { return new UUID(0, n); }
    static BigDecimal n(String value) { return new BigDecimal(value); }
    static Context context() { return new Context(id(1), id(2), id(3), id(4), id(5), id(6), 10, Instant.parse("2026-11-16T00:00:00Z")); }
    // Only stateless selection/replacement validators are used; null repository makes accidental persistence fail.
    final RecipeReferenceAssembler assembler = new RecipeReferenceAssembler(new RecipeOptionService(null, new DefaultUnitConversionEngine(), new ObjectMapper()));
    static Owner variant(List<OptionGroup> groups, List<UUID> toppings) {
        return new Owner(RecipeOwnerType.PRODUCT_VARIANT, id(11), id(21), true, toppings, groups);
    }
    static OwnerFrame frame() { return new OwnerFrame("owner-revision", "fixture-evidence", variant(List.of(), List.of()), Map.of()); }
    static LineResponse line(long ingredient, String quantity, String factor) {
        return new LineResponse(id(ingredient), n(quantity), "g", n("0"), "g", n(factor));
    }
    static PublishedRecipe recipe(long recipe, RecipeOwnerType type, long owner, List<LineResponse> lines,
                                  List<OptionGroup> groups, List<OptionGroupPolicy> policies) {
        var kinds = new HashMap<UUID, IngredientKind>(); lines.forEach(l -> kinds.put(l.ingredientId(), IngredientKind.RAW));
        return new PublishedRecipe(new RecipeResponse(id(recipe), type, id(owner), 1, Instant.parse("2026-11-01T00:00:00Z"),
                "ACTIVE", lines, policies, null, null), new RecipeOptionService.Snapshot(groups, policies), kinds);
    }
    static PublishedRecipe base() { return recipe(100, RecipeOwnerType.PRODUCT_VARIANT, 11, List.of(line(31, "1", "3")), List.of(), List.of()); }
    static void failure(ReferenceFailure.Code code, Runnable run) {
        assertThatThrownBy(run::run).isInstanceOfSatisfying(ReferenceFailure.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }

    @Test void capturesAndResolvesThirdsWithoutPolicyOrLiveLookup() throws Exception {
        var frozen = assembler.capture(context(), frame(), List.of(), base(), List.of());
        var result = frozen.resolve(id(1), id(2), id(4), 1);
        assertThat(result.getFirst().exact()).isEqualTo(new ExactQuantity(BigInteger.ONE, BigInteger.valueOf(3)));
        assertThat(result.getFirst().recipeIds()).containsExactly(id(100));
        assertThat(frozen.resolve(id(1), id(2), id(4), 3).getFirst().exact()).isEqualTo(new ExactQuantity(BigInteger.ONE, BigInteger.ONE));
        var json = new ObjectMapper().readTree(frozen.canonicalJson());
        assertThat(json.get("capturedAt").asText()).isEqualTo("2026-11-16T00:00:00.000000000Z");
        assertThat(json.get("recipes").get(0).get("effectiveFrom").asText()).isEqualTo("2026-11-01T00:00:00.000000000Z");
        assertThat(frozen.digest()).hasSize(64);
        assertThat(frozen.calculationRule()).isEqualTo(RULE);
    }
    @Test void originalCollectionsAndNewBackdatedVersionsCannotChangeCapturedReference() {
        var lines = new ArrayList<>(List.of(line(31, "1", "3")));
        var original = recipe(100, RecipeOwnerType.PRODUCT_VARIANT, 11, lines, List.of(), List.of());
        var captured = assembler.capture(context(), frame(), List.of(), original, List.of());
        String bytes = captured.canonicalJson(), digest = captured.digest();
        var before = captured.resolve(id(1), id(2), id(4), 1);
        lines.set(0, line(31, "99", "1"));
        var backdated = recipe(101, RecipeOwnerType.PRODUCT_VARIANT, 11, List.of(line(31, "99", "1")), List.of(), List.of());
        var changed = assembler.capture(context(), frame(), List.of(), backdated, List.of());
        assertThat(changed.digest()).isNotEqualTo(digest);
        assertThat(captured.digest()).isEqualTo(digest);
        assertThat(captured.canonicalJson()).isEqualTo(bytes);
        assertThat(captured.resolve(id(1), id(2), id(4), 1)).isEqualTo(before);
        assertThatThrownBy(before::clear).isInstanceOf(UnsupportedOperationException.class);
    }
    @Test void appliesSelectedBaseReplacementButNeverToToppingWithSameIngredient() {
        var group = new OptionGroup(id(41), "MULTI", 0, 2, false, List.of(new Option(id(51), false), new Option(id(52), true)));
        var replacement = new QuantityReplacement(id(31), n("0"), "g");
        var rule = new OptionRule(id(51), OptionAction.SET_QUANTITIES, List.of(replacement));
        var policies = List.of(new OptionGroupPolicy(id(41), OptionImpact.ADJUSTS_BASE, List.of(rule)));
        var base = recipe(100, RecipeOwnerType.PRODUCT_VARIANT, 11, List.of(line(31, "10", "1")), List.of(group), policies);
        var topping = recipe(102, RecipeOwnerType.OPTION_ITEM, 52, List.of(line(31, "2", "1")), List.of(), List.of());
        var frame = new OwnerFrame("r1", "fixture-only", variant(List.of(group), List.of(id(52))),
                Map.of(id(52), new Owner(RecipeOwnerType.OPTION_ITEM, id(52), id(21), true, List.of(), List.of())));
        var frozen = assembler.capture(context(), frame, List.of(id(52), id(51)), base, List.of(topping));
        var result = frozen.resolve(id(1), id(2), id(4), 1).getFirst();
        assertThat(result.exact()).isEqualTo(new ExactQuantity(BigInteger.TWO, BigInteger.ONE));
        assertThat(result.recipeIds()).containsExactly(id(100), id(102));
        assertThat(assembler.capture(context(), frame, List.of(id(51), id(52)), base, List.of(topping)).digest()).isEqualTo(frozen.digest());
        failure(INCOMPLETE_REFERENCE, () -> assembler.capture(context(), frame, List.of(id(51), id(52)), base, List.of()));
    }
    @Test void permutationOfRecipeLinesAndDecimalScaleProducesSameCanonicalDigest() {
        var a = recipe(100, RecipeOwnerType.PRODUCT_VARIANT, 11, List.of(line(31, "1.0", "3.00"), line(32, "2", "1")), List.of(), List.of());
        var b = recipe(100, RecipeOwnerType.PRODUCT_VARIANT, 11, List.of(line(32, "2.000", "1.0000"), line(31, "1.000", "3.0000")), List.of(), List.of());
        assertThat(assembler.capture(context(), frame(), List.of(), a, List.of()).digest())
                .isEqualTo(assembler.capture(context(), frame(), List.of(), b, List.of()).digest());
    }
    @Test void refusesScopeMismatchAndQuantityOutsideTheBoundPart() {
        var captured = assembler.capture(context(), frame(), List.of(), base(), List.of());
        failure(REFERENCE_SCOPE_MISMATCH, () -> captured.resolve(id(2), id(2), id(4), 1));
        failure(REFERENCE_SCOPE_MISMATCH, () -> captured.resolve(id(1), id(3), id(4), 1));
        failure(REFERENCE_SCOPE_MISMATCH, () -> captured.resolve(id(1), id(2), id(8), 1));
        failure(REFERENCE_QUANTITY_EXCEEDED, () -> captured.resolve(id(1), id(2), id(4), 0));
        failure(REFERENCE_QUANTITY_EXCEEDED, () -> captured.resolve(id(1), id(2), id(4), 11));
    }
    @Test void missingOptionSnapshotIsNotAssumedDisplayOnly() {
        failure(INCOMPLETE_REFERENCE, () -> assembler.capture(context(), frame(), List.of(), new PublishedRecipe(base().recipe(), null, base().ingredientKinds()), List.of()));
        failure(INCOMPLETE_REFERENCE, () -> new OwnerFrame(" ", "fixture", frame().variant(), Map.of()));
        failure(INCOMPLETE_REFERENCE, () -> assembler.capture(context(), frame(), List.of(), new PublishedRecipe(base().recipe(), base().optionSnapshot(), Map.of()), List.of()));
    }
    @Test void selectedNewRegularOptionWithoutHistoricalPolicyCannotBeCaptured() {
        var group = new OptionGroup(id(41), "SINGLE", 0, 1, false, List.of(new Option(id(51), false)));
        var frame = new OwnerFrame("r1", "fixture", variant(List.of(group), List.of()), Map.of());
        failure(INCOMPLETE_REFERENCE, () -> assembler.capture(context(), frame, List.of(id(51)), base(), List.of()));
        failure(INVALID_SELECTION, () -> assembler.capture(context(), frame, List.of(id(51), id(51)), base(), List.of()));
    }
    @Test void validatesSelectionCountAndRejectsConflictingReplacementRules() {
        var group = new OptionGroup(id(41), "MULTI", 1, 2, true, List.of(new Option(id(51), false), new Option(id(52), false)));
        var rules = List.of(new OptionRule(id(51), OptionAction.SET_QUANTITIES, List.of(new QuantityReplacement(id(31), n("1"), "g"))),
                new OptionRule(id(52), OptionAction.SET_QUANTITIES, List.of(new QuantityReplacement(id(31), n("2"), "g"))));
        var policies = List.of(new OptionGroupPolicy(id(41), OptionImpact.ADJUSTS_BASE, rules));
        var base = recipe(100, RecipeOwnerType.PRODUCT_VARIANT, 11, List.of(line(31, "10", "1")), List.of(group), policies);
        var frame = new OwnerFrame("r1", "fixture", variant(List.of(group), List.of()), Map.of());
        failure(INVALID_SELECTION, () -> assembler.capture(context(), frame, List.of(), base, List.of()));
        failure(INVALID_SELECTION, () -> assembler.capture(context(), frame, List.of(id(51), id(52)), base, List.of()));
    }
    @Test void capturesBtpAsStockedIngredientWithoutExpandingProductionRecipe() {
        var btp = new PublishedRecipe(base().recipe(), base().optionSnapshot(), Map.of(id(31), IngredientKind.SEMI_FINISHED));
        var frozen = assembler.capture(context(), frame(), List.of(), btp, List.of());
        assertThat(frozen.resolve(id(1), id(2), id(4), 1).getFirst().kind()).isEqualTo(IngredientKind.SEMI_FINISHED);
    }
    @Test void boundsMetadataAndRejectsIncompleteOrMismatchedRecipes() {
        failure(REFERENCE_RESOURCE_LIMIT, () -> new OwnerFrame("x".repeat(1025), "fixture", frame().variant(), Map.of()));
        var duplicate = recipe(100, RecipeOwnerType.PRODUCT_VARIANT, 11, List.of(line(31, "1", "1"), line(31, "2", "1")), List.of(), List.of());
        failure(INVALID_REFERENCE, () -> assembler.capture(context(), frame(), List.of(), duplicate, List.of()));
        var otherOwner = recipe(100, RecipeOwnerType.PRODUCT_VARIANT, 12, List.of(line(31, "1", "1")), List.of(), List.of());
        failure(INCOMPLETE_REFERENCE, () -> assembler.capture(context(), frame(), List.of(), otherOwner, List.of()));
    }
    @Test void wholeSnapshotCannotIntroduceMoreThanSixtyFourFactorsForOneIngredient() {
        var owners = new HashMap<UUID, Owner>(); var recipes = new ArrayList<PublishedRecipe>();
        var options = new ArrayList<Option>(); var selected = new ArrayList<UUID>();
        for (int i = 0; i < 65; i++) {
            UUID option = id(1000 + i); options.add(new Option(option, true)); selected.add(option);
            owners.put(option, new Owner(RecipeOwnerType.OPTION_ITEM, option, id(21), true, List.of(), List.of()));
            recipes.add(recipe(2000 + i, RecipeOwnerType.OPTION_ITEM, 1000 + i,
                    List.of(line(31, "1", Integer.toString(10 + i))), List.of(), List.of()));
        }
        var group = new OptionGroup(id(41), "MULTI", 0, 65, false, options);
        var base = recipe(100, RecipeOwnerType.PRODUCT_VARIANT, 11, List.of(line(31, "1", "3")), List.of(group), List.of());
        var frame = new OwnerFrame("r1", "fixture-only", variant(List.of(group), selected), owners);
        failure(REFERENCE_RESOURCE_LIMIT, () -> assembler.capture(context(), frame, selected, base, recipes));
    }
}
