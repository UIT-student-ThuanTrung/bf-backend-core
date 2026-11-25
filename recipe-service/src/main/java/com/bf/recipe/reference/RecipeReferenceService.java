package com.bf.recipe.reference;

import com.bf.common.exception.BadRequestException;
import com.bf.recipe.security.RecipeReferenceSecurity.ServicePrincipal;
import com.bf.recipe.versioned.Recipe;
import com.bf.recipe.versioned.RecipeApi.OptionAction;
import com.bf.recipe.versioned.RecipeApi.OptionImpact;
import com.bf.recipe.versioned.RecipeLine;
import com.bf.recipe.versioned.RecipeLineRepository;
import com.bf.recipe.versioned.RecipeOptionService;
import com.bf.recipe.versioned.RecipeOwnerClient;
import com.bf.recipe.versioned.RecipeOwnerType;
import com.bf.recipe.versioned.VersionedRecipeRepository;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Reference metadata only: no quantity binding, stock effects or historical repair. */
@Service
@RequiredArgsConstructor
public class RecipeReferenceService {
    private final RecipeOwnerClient catalog;
    private final VersionedRecipeRepository recipes;
    private final RecipeLineRepository lines;
    private final RecipeOptionService options;
    private final PlatformTransactionManager transactions;

    public record Request(int schemaVersion, @NotNull UUID requestId, @NotNull UUID tenantId,
                          @NotNull UUID branchId, @NotNull UUID variantId,
                          @NotNull List<@NotNull UUID> optionItemIds) {}
    public record Reference(UUID recipeId, RecipeOwnerType ownerType, UUID ownerId, int version) {}
    public record Problem(String code, RecipeOwnerType ownerType, UUID ownerId) {}
    public record Capture(int schemaVersion, UUID requestId, UUID tenantId, UUID branchId, UUID variantId,
                          List<UUID> selectedOptionItemIds, List<UUID> toppingOptionItemIds,
                          @JsonFormat(shape = JsonFormat.Shape.STRING) Instant resolvedAt, String status, List<Problem> problems) {
        public Capture {
            selectedOptionItemIds = List.copyOf(selectedOptionItemIds);
            toppingOptionItemIds = List.copyOf(toppingOptionItemIds);
            problems = List.copyOf(problems);
        }
    }
    public record ReferenceSet(List<Reference> recipes, Capture capture) {
        public ReferenceSet { recipes = List.copyOf(recipes); }
    }

    public ReferenceSet resolve(Request request, ServicePrincipal principal) {
        if (request == null || request.schemaVersion() != 2 || request.requestId() == null || request.variantId() == null
                || request.optionItemIds() == null || request.optionItemIds().stream().anyMatch(Objects::isNull)
                || new HashSet<>(request.optionItemIds()).size() != request.optionItemIds().size()) {
            throw new ReferenceFailure(400, "INVALID_REFERENCE_SELECTION");
        }
        if (!principal.tenantId().equals(request.tenantId()) || !principal.branchId().equals(request.branchId())) {
            throw new ReferenceFailure(403, "SERVICE_SCOPE_FORBIDDEN");
        }
        var selected = request.optionItemIds().stream().sorted().toList();
        // External I/O completes before the consistent Recipe read starts.
        var owner = catalog.verified(principal.tenantId(), principal.branchId(), request.variantId(), selected);
        final List<UUID> toppings;
        try {
            if (owner == null || owner.ownerType() != RecipeOwnerType.PRODUCT_VARIANT
                    || !request.variantId().equals(owner.ownerId()) || owner.productId() == null) throw metadata();
            if (!owner.active()) throw new BadRequestException("Inactive variant");
            var eligible = options.validateSelection(owner, selected);
            toppings = selected.stream().filter(eligible::contains).toList();
        } catch (BadRequestException invalid) {
            throw new ReferenceFailure(400, "INVALID_REFERENCE_SELECTION");
        } catch (RuntimeException invalidMetadata) {
            throw metadata();
        }
        var transaction = new TransactionTemplate(transactions);
        transaction.setReadOnly(true);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        try {
            return transaction.execute(status -> read(request, owner, selected, toppings, Instant.now()));
        } catch (ReferenceFailure failure) {
            throw failure;
        } catch (DataAccessResourceFailureException | CannotCreateTransactionException unavailable) {
            throw new ReferenceFailure(503, "RECIPE_REFERENCE_UNAVAILABLE");
        } catch (BadRequestException invalid) {
            throw new ReferenceFailure(400, "INVALID_REFERENCE_SELECTION");
        } catch (RuntimeException invalidOrUnavailable) {
            throw metadata();
        }
    }

    private ReferenceSet read(Request request, RecipeOwnerClient.Owner owner, List<UUID> selected,
                              List<UUID> toppings, Instant at) {
        var references = new ArrayList<Reference>();
        var problems = new ArrayList<Problem>();
        var base = effective(request.tenantId(), RecipeOwnerType.PRODUCT_VARIANT, request.variantId(), at);
        if (base == null) {
            problems.add(new Problem("MISSING_EFFECTIVE_FORMULA", RecipeOwnerType.PRODUCT_VARIANT, request.variantId()));
        } else {
            var baseLines = validatedLines(request.tenantId(), base);
            var snapshot = options.load(request.tenantId(), base.getRecipeId());
            validateSnapshot(owner, snapshot, baseLines);
            options.adjust(snapshot, owner, selected).unconfigured().stream().sorted().forEach(id -> problems.add(
                    new Problem("MISSING_OPTION_CONFIGURATION", RecipeOwnerType.OPTION_ITEM, id)));
            references.add(reference(base));
        }
        for (UUID topping : toppings) {
            var recipe = effective(request.tenantId(), RecipeOwnerType.OPTION_ITEM, topping, at);
            if (recipe == null) {
                problems.add(new Problem("MISSING_EFFECTIVE_FORMULA", RecipeOwnerType.OPTION_ITEM, topping));
            } else {
                validatedLines(request.tenantId(), recipe);
                references.add(reference(recipe));
            }
        }
        if (references.stream().map(Reference::recipeId).distinct().count() != references.size()) throw metadata();
        references.sort(Comparator.comparing(r -> r.ownerType() + ":" + r.ownerId()));
        problems.sort(Comparator.comparing(p -> p.code() + ":" + p.ownerType() + ":" + p.ownerId()));
        return new ReferenceSet(references, new Capture(2, request.requestId(), request.tenantId(), request.branchId(),
                request.variantId(), selected, toppings, at, problems.isEmpty() ? "COMPLETE" : "INCOMPLETE", problems));
    }

    private Recipe effective(UUID tenant, RecipeOwnerType type, UUID owner, Instant at) {
        var found = recipes.findFirstByTenantIdAndOwnerTypeAndOwnerIdAndStatusAndEffectiveFromLessThanEqualOrderByEffectiveFromDescVersionDesc(
                tenant, type, owner, "ACTIVE", at);
        if (found.isEmpty()) return null;
        var recipe = found.get();
        if (!tenant.equals(recipe.getTenantId()) || recipe.getRecipeId() == null || recipe.getOwnerType() != type
                || !owner.equals(recipe.getOwnerId()) || recipe.getVersion() < 1 || !"ACTIVE".equals(recipe.getStatus())
                || recipe.getEffectiveFrom() == null || recipe.getEffectiveFrom().isAfter(at)) throw metadata();
        return recipe;
    }

    private Map<UUID, RecipeLine> validatedLines(UUID tenant, Recipe recipe) {
        var found = lines.findByTenantIdAndRecipeIdOrderByIngredientId(tenant, recipe.getRecipeId());
        if (found.isEmpty()) throw metadata();
        var result = new HashMap<UUID, RecipeLine>();
        for (var line : found) {
            if (!tenant.equals(line.getTenantId()) || !recipe.getRecipeId().equals(line.getRecipeId())
                    || line.getIngredientId() == null || line.getQuantity() == null || line.getQuantity().signum() <= 0
                    || line.getUnit() == null || line.getStockUnit() == null || line.getConversionFactor() == null
                    || line.getUnit().isBlank() || line.getStockUnit().isBlank()
                    || line.getConversionFactor().signum() <= 0 || line.getWastePct() == null
                    || line.getWastePct().signum() < 0 || line.getWastePct().compareTo(BigDecimal.valueOf(100)) > 0
                    || result.putIfAbsent(line.getIngredientId(), line) != null) throw metadata();
        }
        return result;
    }

    private void validateSnapshot(RecipeOwnerClient.Owner owner, RecipeOptionService.Snapshot snapshot,
                                  Map<UUID, RecipeLine> base) {
        if (snapshot == null || snapshot.groups() == null || snapshot.policies() == null) throw metadata();
        var historicalToppings = snapshot.groups().stream().flatMap(g -> g.options().stream())
                .filter(RecipeOwnerClient.Option::topping).map(RecipeOwnerClient.Option::optionItemId).toList();
        options.validateCatalog(new RecipeOwnerClient.Owner(RecipeOwnerType.PRODUCT_VARIANT, owner.ownerId(),
                owner.productId(), true, historicalToppings, snapshot.groups()));
        var seen = new HashSet<UUID>();
        for (var policy : snapshot.policies()) {
            if (policy == null || policy.optionGroupId() == null || !seen.add(policy.optionGroupId())
                    || policy.impact() == null || policy.options() == null) throw metadata();
            var group = snapshot.groups().stream().filter(g -> g.optionGroupId().equals(policy.optionGroupId()))
                    .findFirst().orElseThrow(RecipeReferenceService::metadata);
            if (policy.impact() == OptionImpact.DISPLAY_ONLY && !policy.options().isEmpty()) throw metadata();
            var rules = new HashSet<UUID>();
            for (var rule : policy.options()) {
                if (rule == null || rule.optionItemId() == null || !rules.add(rule.optionItemId()) || rule.action() == null
                        || rule.replacements() == null || group.options().stream().noneMatch(o ->
                        !o.topping() && o.optionItemId().equals(rule.optionItemId()))
                        || rule.action() == OptionAction.NO_CHANGE && !rule.replacements().isEmpty()
                        || rule.action() == OptionAction.SET_QUANTITIES && rule.replacements().isEmpty()) throw metadata();
                var ingredients = new HashSet<UUID>();
                for (var replacement : rule.replacements()) {
                    var line = replacement == null ? null : base.get(replacement.ingredientId());
                    if (line == null || !ingredients.add(replacement.ingredientId()) || replacement.quantity() == null
                            || replacement.quantity().signum() < 0 || replacement.quantity().stripTrailingZeros().scale() > 3
                            || replacement.quantity().compareTo(new BigDecimal("999999999.999")) > 0
                            || !line.getUnit().equals(replacement.unit())) throw metadata();
                }
            }
        }
    }

    private static Reference reference(Recipe recipe) {
        return new Reference(recipe.getRecipeId(), recipe.getOwnerType(), recipe.getOwnerId(), recipe.getVersion());
    }
    private static ReferenceFailure metadata() { return new ReferenceFailure(503, "REFERENCE_METADATA_INVALID"); }
    public static final class ReferenceFailure extends RuntimeException {
        private final int status;
        private final String code;
        public ReferenceFailure(int status, String code) { super(code); this.status = status; this.code = code; }
        public int status() { return status; }
        public String code() { return code; }
    }
}
