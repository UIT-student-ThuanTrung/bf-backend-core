package com.bf.order.domain;

import java.util.*;

/** Immutable reference identity, bound to a committed send part, independent of Catalog today. */
public record RecipeReferenceSet(List<Reference> recipes) {
    public enum OwnerType { PRODUCT_VARIANT, OPTION_ITEM }
    public record Reference(UUID recipeId, OwnerType ownerType, UUID ownerId, int version) {
        public Reference {
            Objects.requireNonNull(recipeId);
            Objects.requireNonNull(ownerType);
            Objects.requireNonNull(ownerId);
            if (version < 1) throw new OrderFailure(400, "INVALID_RECIPE_REFERENCE");
        }
    }
    public RecipeReferenceSet {
        if (recipes == null || recipes.isEmpty()) throw new OrderFailure(503, "RECIPE_REFERENCE_REQUIRED");
        var owners = new HashSet<String>();
        for (var reference : recipes) {
            Objects.requireNonNull(reference);
            if (!owners.add(reference.ownerType() + ":" + reference.ownerId()))
                throw new OrderFailure(400, "DUPLICATE_RECIPE_OWNER");
        }
        recipes = recipes.stream().sorted(Comparator.comparing(r -> r.ownerType() + ":" + r.ownerId())).toList();
    }
    public void requireVariant(UUID variantId) {
        if (recipes.stream().filter(r -> r.ownerType() == OwnerType.PRODUCT_VARIANT).count() != 1
                || recipes.stream().noneMatch(r -> r.ownerType() == OwnerType.PRODUCT_VARIANT && r.ownerId().equals(variantId)))
            throw new OrderFailure(503, "RECIPE_REFERENCE_MISMATCH");
    }
    public void requireSelection(UUID variantId, Collection<UUID> selectedOptions) {
        requireVariant(variantId);
        if (recipes.stream().anyMatch(r -> r.ownerType() == OwnerType.OPTION_ITEM && !selectedOptions.contains(r.ownerId())))
            throw new OrderFailure(503, "RECIPE_REFERENCE_MISMATCH");
    }
}
