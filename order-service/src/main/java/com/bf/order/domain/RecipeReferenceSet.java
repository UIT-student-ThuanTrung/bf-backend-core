package com.bf.order.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Frozen reference metadata; completeness never certifies a stock instruction or I1 binding. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RecipeReferenceSet(List<Reference> recipes, Capture capture) {
    public enum OwnerType { PRODUCT_VARIANT, OPTION_ITEM }
    public record Reference(UUID recipeId, OwnerType ownerType, UUID ownerId, int version) {
        public Reference {
            Objects.requireNonNull(recipeId);
            Objects.requireNonNull(ownerType);
            Objects.requireNonNull(ownerId);
            if (version < 1) throw new OrderFailure(400, "INVALID_RECIPE_REFERENCE");
        }
    }
    public record Problem(String code, OwnerType ownerType, UUID ownerId) {
        public Problem {
            if (code == null || ownerType == null || ownerId == null) throw invalid();
        }
    }
    public record Capture(int schemaVersion, UUID requestId, UUID tenantId, UUID branchId, UUID variantId,
                          List<UUID> selectedOptionItemIds, List<UUID> toppingOptionItemIds,
                          Instant resolvedAt, String status, List<Problem> problems) {
        public Capture {
            if (schemaVersion != 2 || requestId == null || tenantId == null || branchId == null || variantId == null
                    || resolvedAt == null || !List.of("COMPLETE", "INCOMPLETE").contains(status)
                    || problems == null || problems.stream().anyMatch(Objects::isNull)) throw invalid();
            selectedOptionItemIds = unique(selectedOptionItemIds);
            toppingOptionItemIds = unique(toppingOptionItemIds);
            if (!selectedOptionItemIds.containsAll(toppingOptionItemIds)) throw invalid();
            problems = List.copyOf(problems);
        }
    }

    /** Historical reads/test doubles only. New HTTP ingress requires a verified v2 capture. */
    public RecipeReferenceSet(List<Reference> recipes) { this(recipes, null); }

    public RecipeReferenceSet {
        if (recipes == null || capture == null && recipes.isEmpty()) {
            throw new OrderFailure(503, "RECIPE_REFERENCE_REQUIRED");
        }
        var owners = new HashSet<String>();
        var identities = new HashSet<UUID>();
        for (var reference : recipes) {
            Objects.requireNonNull(reference);
            if (!owners.add(key(reference.ownerType(), reference.ownerId()))) {
                throw new OrderFailure(400, "DUPLICATE_RECIPE_OWNER");
            }
            if (capture != null && !identities.add(reference.recipeId())) throw invalid();
        }
        recipes = recipes.stream().sorted(Comparator.comparing(r -> key(r.ownerType(), r.ownerId()))).toList();
        if (capture != null) validateCapture(recipes, capture, owners);
    }

    private static void validateCapture(List<Reference> recipes, Capture capture, Set<String> owners) {
        var required = new HashSet<String>();
        required.add(key(OwnerType.PRODUCT_VARIANT, capture.variantId()));
        capture.toppingOptionItemIds().forEach(id -> required.add(key(OwnerType.OPTION_ITEM, id)));
        if (!required.containsAll(owners)) throw invalid();
        var missing = new HashSet<String>();
        var seen = new HashSet<String>();
        for (var problem : capture.problems()) {
            var owner = key(problem.ownerType(), problem.ownerId());
            if (!seen.add(problem.code() + ":" + owner)) throw invalid();
            if ("MISSING_EFFECTIVE_FORMULA".equals(problem.code())) {
                if (!required.contains(owner) || owners.contains(owner) || !missing.add(owner)) throw invalid();
            } else if ("MISSING_OPTION_CONFIGURATION".equals(problem.code())) {
                if (problem.ownerType() != OwnerType.OPTION_ITEM
                        || !capture.selectedOptionItemIds().contains(problem.ownerId())
                        || capture.toppingOptionItemIds().contains(problem.ownerId())
                        || !owners.contains(key(OwnerType.PRODUCT_VARIANT, capture.variantId()))) throw invalid();
            } else throw invalid();
        }
        var coverage = new HashSet<>(owners);
        coverage.addAll(missing);
        if (!coverage.equals(required) || "COMPLETE".equals(capture.status()) != capture.problems().isEmpty()) throw invalid();
    }

    @JsonIgnore
    public String verificationStatus() { return capture == null ? "LEGACY_UNVERIFIED" : capture.status(); }

    public void requireVariant(UUID variantId) {
        if (capture != null) {
            if (!capture.variantId().equals(variantId)) throw new OrderFailure(503, "RECIPE_REFERENCE_MISMATCH");
            return; // Exact coverage, including any typed missing base, was checked at construction.
        }
        if (recipes.stream().filter(r -> r.ownerType() == OwnerType.PRODUCT_VARIANT).count() != 1
                || recipes.stream().noneMatch(r -> r.ownerType() == OwnerType.PRODUCT_VARIANT && r.ownerId().equals(variantId)))
            throw new OrderFailure(503, "RECIPE_REFERENCE_MISMATCH");
    }

    public void requireSelection(UUID variantId, Collection<UUID> selectedOptions) {
        requireVariant(variantId);
        if (capture != null && (selectedOptions.size() != capture.selectedOptionItemIds().size()
                || !new HashSet<>(selectedOptions).equals(new HashSet<>(capture.selectedOptionItemIds())))) throw invalid();
        if (recipes.stream().anyMatch(r -> r.ownerType() == OwnerType.OPTION_ITEM && !selectedOptions.contains(r.ownerId())))
            throw new OrderFailure(503, "RECIPE_REFERENCE_MISMATCH");
    }

    public void requireV2(UUID requestId, UUID tenant, UUID branch, UUID variant, List<UUID> selectedOptions) {
        if (capture == null || !requestId.equals(capture.requestId()) || !tenant.equals(capture.tenantId())
                || !branch.equals(capture.branchId())) throw invalid();
        requireSelection(variant, selectedOptions);
    }

    private static List<UUID> unique(List<UUID> values) {
        if (values == null || values.stream().anyMatch(Objects::isNull)
                || new HashSet<>(values).size() != values.size()) throw invalid();
        return values.stream().sorted().toList();
    }
    private static String key(OwnerType type, UUID owner) { return type + ":" + owner; }
    private static OrderFailure invalid() { return new OrderFailure(503, "INVALID_RECIPE_REFERENCE_CAPTURE"); }
}
