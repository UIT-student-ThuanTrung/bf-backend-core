package com.bf.recipe.versioned;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

public final class RecipeApi {
    private RecipeApi() {}
    public record LineRequest(@NotNull UUID ingredientId,
            @NotNull @Positive @Digits(integer = 9, fraction = 3) BigDecimal quantity,
            @NotBlank @Size(max = 30) String unit,
            @NotNull @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal wastePct,
            @Positive @Digits(integer = 8, fraction = 4) BigDecimal customFactor) {}
    public enum OptionImpact { DISPLAY_ONLY, ADJUSTS_BASE }
    public enum OptionAction { NO_CHANGE, SET_QUANTITIES }
    public record QuantityReplacement(@NotNull UUID ingredientId,
            @NotNull @DecimalMin("0") @Digits(integer = 9, fraction = 3) BigDecimal quantity,
            @NotBlank @Size(max = 30) String unit) {}
    public record OptionRule(@NotNull UUID optionItemId, @NotNull OptionAction action,
            @NotNull List<@NotNull @Valid QuantityReplacement> replacements) {}
    public record OptionGroupPolicy(@NotNull UUID optionGroupId, @NotNull OptionImpact impact,
            @NotNull List<@NotNull @Valid OptionRule> options) {}
    public record PublishRequest(Instant effectiveFrom, @NotEmpty List<@NotNull @Valid LineRequest> lines,
            List<@NotNull @Valid OptionGroupPolicy> optionPolicies,
            @Positive @Digits(integer = 9, fraction = 3) BigDecimal outputQuantity, @Size(max = 30) String outputUnit) {
        public PublishRequest(Instant effectiveFrom, List<LineRequest> lines, List<OptionGroupPolicy> policies) {
            this(effectiveFrom, lines, policies, null, null);
        }
        public PublishRequest(Instant effectiveFrom, List<LineRequest> lines) { this(effectiveFrom, lines, List.of()); }
    }
    public record LineResponse(UUID ingredientId, BigDecimal quantity, String unit, BigDecimal wastePct,
            String stockUnit, BigDecimal conversionFactor) {}
    public record RecipeResponse(UUID recipeId, RecipeOwnerType ownerType, UUID ownerId, int version,
            Instant effectiveFrom, String status, List<LineResponse> lines, List<OptionGroupPolicy> optionPolicies,
            BigDecimal outputQuantity, String outputUnit) {}
    public record RecipeReference(UUID recipeId, RecipeOwnerType ownerType, UUID ownerId, int version) {}
    public record Deduction(UUID ingredientId, BigDecimal totalStockDeduction, String stockUnit) {}
    public record Warning(RecipeOwnerType ownerType, UUID ownerId, String message) {}
    public record PreviewResponse(Instant at, List<RecipeReference> recipes, List<Deduction> deductions,
            List<Warning> warnings) {}
}
