package com.bf.recipe.consumption;

import com.bf.recipe.versioned.*;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;
import java.io.IOException;
import java.math.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeFormatterBuilder;
import java.util.*;
import static com.bf.recipe.versioned.RecipeApi.*;
import static com.bf.recipe.versioned.RecipeOwnerClient.*;
import static com.bf.recipe.consumption.ConsumptionQuantityCalculator.*;
import static com.bf.recipe.consumption.ReferenceFailure.Code.*;

/** Detached assembly only. The future service must authenticate/verify the owner frame before calling capture. */
public final class RecipeReferenceAssembler {
    public static final String RULE = "US18_FROZEN_RECIPE_RATIONAL_V1";
    private final RecipeOptionService optionValidator;
    private final ObjectMapper mapper;

    public RecipeReferenceAssembler(RecipeOptionService optionValidator) {
        this.optionValidator = Objects.requireNonNull(optionValidator);
        var decimals = new SimpleModule();
        decimals.addSerializer(BigDecimal.class, new StdSerializer<>(BigDecimal.class) {
            @Override public void serialize(BigDecimal value, JsonGenerator generator, SerializerProvider provider) throws IOException {
                if (value.precision() > 1024 || value.scale() < -1024 || value.scale() > 1024) fail(REFERENCE_RESOURCE_LIMIT);
                generator.writeString(value.stripTrailingZeros().toPlainString());
            }
        });
        mapper = new ObjectMapper().findAndRegisterModules().registerModule(decimals)
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    public record Context(UUID tenantId, UUID branchId, UUID orderId, UUID sendPartId,
                          UUID bindingRequestId, UUID referenceSetId, int quantity, Instant capturedAt) {
        public Context {
            require(tenantId); require(branchId); require(orderId); require(sendPartId);
            require(bindingRequestId); require(referenceSetId); require(capturedAt);
            if (quantity < 1) fail(INVALID_REFERENCE);
        }
    }
    /** Evidence is opaque provenance, not proof: this class never certifies an authority. */
    public record OwnerFrame(String revision, String evidenceRef, Owner variant, Map<UUID, Owner> toppings) {
        public OwnerFrame {
            text(revision); text(evidenceRef); require(variant); require(toppings);
            if (toppings.size() > 256) fail(REFERENCE_RESOURCE_LIMIT);
        }
    }
    public record PublishedRecipe(RecipeResponse recipe, RecipeOptionService.Snapshot optionSnapshot,
                                  Map<UUID, IngredientKind> ingredientKinds) {
        public PublishedRecipe { require(recipe); require(ingredientKinds); }
    }
    public record Component(UUID ingredientId, IngredientKind kind, String stockUnit, ExactQuantity exact,
                            List<UUID> recipeIds) {
        public Component { recipeIds = List.copyOf(recipeIds); }
    }
    private record CapturedTerm(UUID recipeId, Term term) {}

    public static final class FrozenReferenceSet {
        private final Context context;
        private final String canonicalJson;
        private final String digest;
        private final List<CapturedTerm> terms;
        private FrozenReferenceSet(Context context, String canonicalJson, List<CapturedTerm> terms) {
            this.context = context; this.canonicalJson = canonicalJson;
            this.digest = ReferenceCanonicalJson.digest(canonicalJson); this.terms = List.copyOf(terms);
        }
        public Context context() { return context; }
        public String canonicalJson() { return canonicalJson; }
        public String digest() { return digest; }
        public String calculationRule() { return RULE; }

        /** Reads only captured immutable terms. Does not read current Catalog/Recipe or write stock. */
        public List<Component> resolve(UUID tenant, UUID branch, UUID sendPart, int quantityDelta) {
            if (!context.tenantId().equals(tenant) || !context.branchId().equals(branch) || !context.sendPartId().equals(sendPart))
                fail(REFERENCE_SCOPE_MISMATCH);
            if (quantityDelta < 1 || quantityDelta > context.quantity()) fail(REFERENCE_QUANTITY_EXCEEDED);
            var results = new TreeMap<UUID, Component>(Comparator.comparing(UUID::toString));
            for (var captured : terms) {
                var term = captured.term();
                BigInteger numerator = term.effectiveQuantity().unscaledValue().multiply(BigInteger.valueOf(quantityDelta))
                        .multiply(BigInteger.valueOf(10000).add(term.wastePct().unscaledValue()));
                var exact = new ExactQuantity(numerator, BigInteger.valueOf(1000).multiply(term.conversionFactor().unscaledValue()));
                var previous = results.get(term.ingredientId());
                var recipes = new TreeSet<UUID>(Comparator.comparing(UUID::toString)); recipes.add(captured.recipeId());
                if (previous != null) {
                    exact = exact.plus(previous.exact()); recipes.addAll(previous.recipeIds());
                }
                results.put(term.ingredientId(), new Component(term.ingredientId(), term.kind(), term.stockUnit(), exact, new ArrayList<>(recipes)));
            }
            return List.copyOf(results.values());
        }
    }

    public FrozenReferenceSet capture(Context context, OwnerFrame frame, List<UUID> selectedOptions,
                                      PublishedRecipe base, List<PublishedRecipe> toppingRecipes) {
        require(context); require(frame); require(selectedOptions); require(base); require(toppingRecipes);
        if (selectedOptions.size() > 4096 || toppingRecipes.size() > 256) fail(REFERENCE_RESOURCE_LIMIT);
        var budget = new CaptureBudget();
        var selected = sortedUnique(selectedOptions);
        var variant = ownerCopy(frame.variant(), budget);
        if (!variant.active() || variant.ownerType() != RecipeOwnerType.PRODUCT_VARIANT) fail(INVALID_SELECTION);
        var normalizedBase = recipeCopy(base.recipe(), budget);
        requireRecipe(normalizedBase, RecipeOwnerType.PRODUCT_VARIANT, variant.ownerId(), context.capturedAt());
        if (base.optionSnapshot() == null) fail(INCOMPLETE_REFERENCE); // absent is not DISPLAY_ONLY.
        var snapshot = snapshotCopy(base.optionSnapshot(), budget);
        if (!snapshot.policies().equals(normalizedBase.optionPolicies())) fail(INCOMPLETE_REFERENCE);
        Set<UUID> toppingIds;
        RecipeOptionService.Adjustment adjustment;
        try {
            var historicalToppings = snapshot.groups().stream().flatMap(g -> g.options().stream()).filter(Option::topping)
                    .map(Option::optionItemId).toList();
            optionValidator.validateCatalog(new Owner(RecipeOwnerType.PRODUCT_VARIANT, variant.ownerId(), variant.productId(),
                    true, historicalToppings, snapshot.groups()));
            toppingIds = new HashSet<>(optionValidator.validateSelection(variant, selected));
            toppingIds.retainAll(selected);
            adjustment = optionValidator.adjust(snapshot, variant, selected);
        } catch (RuntimeException ex) { throw new ReferenceFailure(INVALID_SELECTION); }
        if (!adjustment.unconfigured().isEmpty()) fail(INCOMPLETE_REFERENCE);
        var baseLines = new HashMap<UUID, LineResponse>();
        normalizedBase.lines().forEach(l -> baseLines.put(l.ingredientId(), l));
        for (var policy : snapshot.policies()) for (var rule : policy.options()) {
            if (!selected.contains(rule.optionItemId())) continue;
            for (var replacement : rule.replacements()) {
                var line = baseLines.get(replacement.ingredientId());
                if (line == null || !line.unit().equals(replacement.unit())) fail(INCOMPLETE_REFERENCE);
            }
        }
        if (!frame.toppings().keySet().equals(toppingIds)) fail(INCOMPLETE_REFERENCE);
        var byOwner = new HashMap<UUID, PublishedRecipe>();
        for (var topping : toppingRecipes) {
            require(topping);
            if (byOwner.putIfAbsent(topping.recipe().ownerId(), topping) != null) fail(INVALID_REFERENCE);
        }
        if (!byOwner.keySet().equals(toppingIds)) fail(INCOMPLETE_REFERENCE);
        var terms = new ArrayList<CapturedTerm>();
        append(terms, normalizedBase, base.ingredientKinds(), adjustment.quantities());
        var recipes = new ArrayList<RecipeResponse>(); recipes.add(normalizedBase);
        var ownerSnapshots = new ArrayList<Owner>(); ownerSnapshots.add(variant);
        var recipeIds = new HashSet<UUID>(); recipeIds.add(normalizedBase.recipeId());
        for (UUID toppingId : toppingIds.stream().sorted(Comparator.comparing(UUID::toString)).toList()) {
            var owner = ownerCopy(frame.toppings().get(toppingId), budget);
            if (!owner.active() || owner.ownerType() != RecipeOwnerType.OPTION_ITEM || !toppingId.equals(owner.ownerId())) fail(INVALID_SELECTION);
            var source = byOwner.get(toppingId); var recipe = recipeCopy(source.recipe(), budget);
            requireRecipe(recipe, RecipeOwnerType.OPTION_ITEM, toppingId, context.capturedAt());
            if (!recipeIds.add(recipe.recipeId())) fail(INVALID_REFERENCE);
            append(terms, recipe, source.ingredientKinds(), Map.of()); // base replacements never change toppings.
            recipes.add(recipe); ownerSnapshots.add(owner);
        }
        terms.sort(Comparator.comparing(t -> t.term().termId().toString()));
        var units = new HashMap<UUID, String>(); var kinds = new HashMap<UUID, IngredientKind>();
        var factors = new HashMap<UUID, Set<BigInteger>>();
        for (var t : terms) {
            var term = t.term();
            if (units.putIfAbsent(term.ingredientId(), term.stockUnit()) != null
                    && !units.get(term.ingredientId()).equals(term.stockUnit())) fail(INVALID_REFERENCE);
            if (kinds.putIfAbsent(term.ingredientId(), term.kind()) != null
                    && kinds.get(term.ingredientId()) != term.kind()) fail(INVALID_REFERENCE);
            var admitted = factors.computeIfAbsent(term.ingredientId(), ignored -> new HashSet<>());
            admitted.add(term.conversionFactor().unscaledValue());
            if (admitted.size() > QuantityResources.FACTORS) fail(REFERENCE_RESOURCE_LIMIT);
        }
        if (units.size() > 128) fail(REFERENCE_RESOURCE_LIMIT);
        recipes.sort(Comparator.comparing(r -> r.recipeId().toString()));
        ownerSnapshots.sort(Comparator.comparing((Owner o) -> o.ownerType().name()).thenComparing(o -> o.ownerId().toString()));
        var payload = new TreeMap<String, Object>();
        payload.put("schemaVersion", 2); payload.put("canonicalizationRevision", "BF_US18_CANON_V2");
        payload.put("calculationRuleRevision", RULE);
        payload.put("tenantId", context.tenantId()); payload.put("branchId", context.branchId());
        payload.put("orderId", context.orderId()); payload.put("sendPartId", context.sendPartId());
        payload.put("bindingRequestId", context.bindingRequestId()); payload.put("referenceSetId", context.referenceSetId());
        payload.put("quantity", context.quantity());
        payload.put("capturedAt", new DateTimeFormatterBuilder().appendInstant(9).toFormatter().format(context.capturedAt()));
        payload.put("ownerRevision", frame.revision()); payload.put("ownerEvidenceRef", frame.evidenceRef());
        payload.put("ownerHistory", ownerSnapshots); payload.put("selectedOptionItemIds", selected);
        payload.put("recipes", recipes); payload.put("selectionReplacementSnapshot", snapshot);
        payload.put("terms", terms);
        // sourceRecipe effectiveFrom is also a canonical nanosecond UTC string, not Jackson timestamp numbers.
        var tree = mapper.valueToTree(payload);
        normalizeTimes(tree);
        return new FrozenReferenceSet(context, ReferenceCanonicalJson.encode(tree), terms);
    }

    private void append(List<CapturedTerm> terms, RecipeResponse recipe, Map<UUID, IngredientKind> kinds,
                        Map<UUID, BigDecimal> replacements) {
        var ids = new HashSet<UUID>();
        for (var line : recipe.lines()) {
            if (!ids.add(line.ingredientId())) fail(INVALID_REFERENCE);
            if (terms.size() >= 256) fail(REFERENCE_RESOURCE_LIMIT);
            var kind = kinds.get(line.ingredientId()); if (kind == null) fail(INCOMPLETE_REFERENCE);
            UUID termId = UUID.nameUUIDFromBytes((recipe.recipeId() + ":" + line.ingredientId()).getBytes(StandardCharsets.UTF_8));
            terms.add(new CapturedTerm(recipe.recipeId(), new Term(termId, line.ingredientId(), kind, line.stockUnit(),
                    replacements.getOrDefault(line.ingredientId(), line.quantity()), line.wastePct(), line.conversionFactor())));
        }
        if (!kinds.keySet().equals(ids) || !ids.containsAll(replacements.keySet())) fail(INCOMPLETE_REFERENCE);
    }

    private RecipeResponse recipeCopy(RecipeResponse recipe, CaptureBudget budget) {
        require(recipe); require(recipe.lines()); require(recipe.optionPolicies());
        if (recipe.lines().isEmpty()) fail(INCOMPLETE_REFERENCE);
        if (recipe.lines().size() > 256) fail(REFERENCE_RESOURCE_LIMIT);
        budget.take(recipe.lines().size());
        var lines = new ArrayList<LineResponse>();
        for (var line : recipe.lines()) {
            require(line); require(line.ingredientId()); require(line.quantity()); text(line.unit());
            if (line.quantity().signum() <= 0) fail(INVALID_REFERENCE);
            lines.add(line);
        }
        lines.sort(Comparator.comparing(l -> l.ingredientId().toString()));
        return new RecipeResponse(recipe.recipeId(), recipe.ownerType(), recipe.ownerId(), recipe.version(), recipe.effectiveFrom(),
                recipe.status(), List.copyOf(lines), policiesCopy(recipe.optionPolicies(), budget), recipe.outputQuantity(), recipe.outputUnit());
    }
    private RecipeOptionService.Snapshot snapshotCopy(RecipeOptionService.Snapshot snapshot, CaptureBudget budget) {
        return new RecipeOptionService.Snapshot(groupsCopy(snapshot.groups(), budget), policiesCopy(snapshot.policies(), budget));
    }
    private Owner ownerCopy(Owner owner, CaptureBudget budget) {
        require(owner); require(owner.ownerType()); require(owner.ownerId()); require(owner.allowedOptionItemIds());
        return new Owner(owner.ownerType(), owner.ownerId(), owner.productId(), owner.active(),
                sortedUnique(owner.allowedOptionItemIds()), groupsCopy(owner.optionGroups(), budget));
    }
    private List<OptionGroup> groupsCopy(List<OptionGroup> groups, CaptureBudget budget) {
        require(groups); if (groups.size() > 4096) fail(REFERENCE_RESOURCE_LIMIT);
        budget.take(groups.size());
        var result = new ArrayList<OptionGroup>(); var ids = new HashSet<UUID>(); long items = 0;
        for (var group : groups) {
            require(group); require(group.optionGroupId()); require(group.options());
            if (!ids.add(group.optionGroupId())) fail(INVALID_REFERENCE);
            items += group.options().size(); if (items > 4096) fail(REFERENCE_RESOURCE_LIMIT);
            budget.take(group.options().size());
            var options = new ArrayList<>(group.options());
            options.forEach(o -> { require(o); require(o.optionItemId()); });
            options.sort(Comparator.comparing(o -> o.optionItemId().toString()));
            result.add(new OptionGroup(group.optionGroupId(), group.selectionType(), group.minSelect(), group.maxSelect(), group.required(), List.copyOf(options)));
        }
        result.sort(Comparator.comparing(g -> g.optionGroupId().toString())); return List.copyOf(result);
    }
    private List<OptionGroupPolicy> policiesCopy(List<OptionGroupPolicy> policies, CaptureBudget budget) {
        require(policies); if (policies.size() > 4096) fail(REFERENCE_RESOURCE_LIMIT);
        budget.take(policies.size());
        var result = new ArrayList<OptionGroupPolicy>(); var groups = new HashSet<UUID>();
        long ruleCount = 0, replacementCount = 0;
        for (var policy : policies) {
            require(policy); require(policy.optionGroupId()); require(policy.impact()); require(policy.options());
            if (!groups.add(policy.optionGroupId())) fail(INVALID_REFERENCE);
            ruleCount += policy.options().size(); if (ruleCount > 4096) fail(REFERENCE_RESOURCE_LIMIT);
            budget.take(policy.options().size());
            var rules = new ArrayList<OptionRule>(); var ids = new HashSet<UUID>();
            for (var rule : policy.options()) {
                require(rule); require(rule.optionItemId()); require(rule.action()); require(rule.replacements());
                if (!ids.add(rule.optionItemId())) fail(INVALID_REFERENCE);
                replacementCount += rule.replacements().size(); if (replacementCount > 4096) fail(REFERENCE_RESOURCE_LIMIT);
                budget.take(rule.replacements().size());
                var replacements = new ArrayList<>(rule.replacements());
                var replaced = new HashSet<UUID>();
                for (var replacement : replacements) {
                    require(replacement); require(replacement.ingredientId()); require(replacement.quantity()); text(replacement.unit());
                    if (!replaced.add(replacement.ingredientId()) || replacement.quantity().signum() < 0
                            || replacement.quantity().stripTrailingZeros().scale() > 3
                            || replacement.quantity().compareTo(new BigDecimal("999999999.999")) > 0) fail(INVALID_REFERENCE);
                }
                if (rule.action() == OptionAction.NO_CHANGE && !replacements.isEmpty()
                        || rule.action() == OptionAction.SET_QUANTITIES && replacements.isEmpty()) fail(INVALID_REFERENCE);
                replacements.sort(Comparator.comparing(r -> r.ingredientId().toString()));
                rules.add(new OptionRule(rule.optionItemId(), rule.action(), List.copyOf(replacements)));
            }
            rules.sort(Comparator.comparing(r -> r.optionItemId().toString()));
            result.add(new OptionGroupPolicy(policy.optionGroupId(), policy.impact(), List.copyOf(rules)));
        }
        result.sort(Comparator.comparing(p -> p.optionGroupId().toString())); return List.copyOf(result);
    }
    private static List<UUID> sortedUnique(List<UUID> values) {
        if (values.size() > 4096) fail(REFERENCE_RESOURCE_LIMIT);
        var sorted = new TreeSet<UUID>(Comparator.comparing(UUID::toString));
        for (var id : values) { require(id); if (!sorted.add(id)) fail(INVALID_SELECTION); }
        return List.copyOf(sorted);
    }
    private static void requireRecipe(RecipeResponse recipe, RecipeOwnerType type, UUID owner, Instant at) {
        require(recipe.recipeId()); require(recipe.effectiveFrom());
        if (recipe.ownerType() != type || !owner.equals(recipe.ownerId()) || recipe.version() < 1
                || !"ACTIVE".equals(recipe.status()) || recipe.effectiveFrom().isAfter(at)) fail(INCOMPLETE_REFERENCE);
    }
    private void normalizeTimes(JsonNode node) {
        if (node.isObject()) {
            var effective = node.get("effectiveFrom");
            if (effective != null && !effective.isNull()) {
                // mapper writes Instants as strings; parse then normalize to the contract's exact format.
                Instant time = Instant.parse(effective.asText());
                ((com.fasterxml.jackson.databind.node.ObjectNode) node).put("effectiveFrom",
                        new DateTimeFormatterBuilder().appendInstant(9).toFormatter().format(time));
            }
            node.properties().forEach(e -> normalizeTimes(e.getValue()));
        } else if (node.isArray()) for (var element : node) normalizeTimes(element);
    }
    private static final class CaptureBudget {
        private long remaining = 4096;
        void take(int count) {
            if (count < 0 || count > remaining) fail(REFERENCE_RESOURCE_LIMIT);
            remaining -= count;
        }
    }
    private static void require(Object value) { if (value == null) fail(INVALID_REFERENCE); }
    private static void text(String value) {
        if (value == null || value.isBlank()) fail(INCOMPLETE_REFERENCE);
        if (value.length() > 1024 || value.getBytes(StandardCharsets.UTF_8).length > 1024) fail(REFERENCE_RESOURCE_LIMIT);
    }
    private static void fail(ReferenceFailure.Code code) { throw new ReferenceFailure(code); }
}
