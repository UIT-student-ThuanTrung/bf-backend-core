package com.bf.recipe.versioned;

import com.bf.common.exception.BadRequestException;
import com.bf.recipe.exception.ServiceUnavailableException;
import com.bf.recipe.uom.UnitConversionEngine;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.math.*;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import static com.bf.recipe.versioned.RecipeApi.*;
import static com.bf.recipe.versioned.RecipeOwnerClient.*;

@Service @RequiredArgsConstructor
public class RecipeOptionService {
    private final RecipeOptionConfigurationRepository configurations;
    private final UnitConversionEngine units;
    private final ObjectMapper mapper;

    public record Snapshot(List<OptionGroup> groups, List<OptionGroupPolicy> policies) {}
    public record Adjustment(Map<UUID, BigDecimal> quantities, List<UUID> unconfigured) {}

    public Snapshot prepare(RecipeOwnerType type, Owner owner, List<OptionGroupPolicy> requested, List<RecipeLine> lines) {
        var policies = requested == null ? List.<OptionGroupPolicy>of() : requested;
        if (type != RecipeOwnerType.PRODUCT_VARIANT) {
            if (!policies.isEmpty()) throw invalid("Chỉ công thức Size được điều chỉnh nguyên liệu nền");
            return new Snapshot(List.of(), List.of());
        }
        validateCatalog(owner);
        var byGroup = new HashMap<UUID, OptionGroupPolicy>();
        for (var policy : policies) {
            if (byGroup.putIfAbsent(policy.optionGroupId(), policy) != null) throw invalid("Trùng nhóm cấu hình");
        }
        var base = lines.stream().collect(Collectors.toMap(RecipeLine::getIngredientId, Function.identity()));
        var normalized = new ArrayList<OptionGroupPolicy>();
        var groupByOption = new HashMap<UUID, OptionGroup>();
        for (var group : owner.optionGroups()) {
            var nonToppings = group.options().stream().filter(option -> !option.topping()).toList();
            var policy = byGroup.remove(group.optionGroupId());
            if (nonToppings.isEmpty()) {
                if (policy != null) throw invalid("Nhóm chỉ có Topping dùng công thức riêng");
                continue;
            }
            if (policy == null) throw invalid("Phải xác nhận nhóm không đổi định lượng hoặc cấu hình điều chỉnh");
            if (policy.impact() == OptionImpact.DISPLAY_ONLY) {
                if (!policy.options().isEmpty()) throw invalid("Nhóm không ảnh hưởng định lượng không nhận quy tắc thay lượng");
                normalized.add(policy);
                continue;
            }
            var rules = new HashMap<UUID, OptionRule>();
            for (var rule : policy.options()) {
                if (rules.putIfAbsent(rule.optionItemId(), rule) != null) throw invalid("Trùng cấu hình lựa chọn");
            }
            var normalizedRules = new ArrayList<OptionRule>();
            for (var option : nonToppings) {
                var rule = rules.remove(option.optionItemId());
                if (rule == null) throw invalid("Mỗi lựa chọn phải có NO_CHANGE hoặc SET_QUANTITIES");
                if (rule.action() == OptionAction.NO_CHANGE && !rule.replacements().isEmpty())
                    throw invalid("NO_CHANGE không nhận lượng thay thế");
                if (rule.action() == OptionAction.SET_QUANTITIES && rule.replacements().isEmpty())
                    throw invalid("SET_QUANTITIES phải có nguyên liệu thay thế");
                var replacements = new ArrayList<QuantityReplacement>();
                var seen = new HashSet<UUID>();
                for (var replacement : rule.replacements()) {
                    if (!seen.add(replacement.ingredientId())) throw invalid("Trùng nguyên liệu điều chỉnh trong một lựa chọn");
                    var line = base.get(replacement.ingredientId());
                    if (line == null) throw invalid("Nguyên liệu điều chỉnh phải thuộc công thức nền");
                    var factor = units.calculateConversionFactor(line.getUnit(), replacement.unit()).conversionFactor();
                    if (factor.signum() <= 0) throw invalid("Hệ số quy đổi không đủ độ chính xác");
                    BigDecimal converted;
                    try { converted = replacement.quantity().divide(factor, 3, RoundingMode.UNNECESSARY); }
                    catch (ArithmeticException ex) { throw invalid("Lượng thay thế sau quy đổi phải biểu diễn chính xác với 3 số lẻ"); }
                    if (converted.precision() > 12) throw invalid("Lượng thay thế vượt độ chính xác lưu trữ");
                    replacements.add(new QuantityReplacement(line.getIngredientId(), converted, line.getUnit()));
                }
                normalizedRules.add(new OptionRule(rule.optionItemId(), rule.action(), replacements));
                groupByOption.put(option.optionItemId(), group);
            }
            if (!rules.isEmpty()) throw invalid("Lựa chọn không thuộc nhóm hoặc là Topping");
            normalized.add(new OptionGroupPolicy(group.optionGroupId(), policy.impact(), normalizedRules));
        }
        if (!byGroup.isEmpty()) throw invalid("Nhóm cấu hình không thuộc món hoặc đã ẩn");
        var setters = normalized.stream().flatMap(policy -> policy.options().stream())
                .filter(rule -> rule.action() == OptionAction.SET_QUANTITIES).toList();
        for (int i = 0; i < setters.size(); i++) {
            for (int j = i + 1; j < setters.size(); j++) {
                var left = setters.get(i); var right = setters.get(j);
                var a = groupByOption.get(left.optionItemId()); var b = groupByOption.get(right.optionItemId());
                boolean exclusive = a.optionGroupId().equals(b.optionGroupId()) && maximum(a) <= 1;
                if (!exclusive && left.replacements().stream().anyMatch(x -> right.replacements().stream()
                        .anyMatch(y -> x.ingredientId().equals(y.ingredientId()))))
                    throw invalid("Các lựa chọn có thể chọn đồng thời không được thay cùng nguyên liệu");
            }
        }
        return new Snapshot(owner.optionGroups(), normalized);
    }

    public void save(UUID tenant, UUID recipeId, Snapshot snapshot) {
        var entity = new RecipeOptionConfiguration();
        entity.setTenantId(tenant); entity.setRecipeId(recipeId);
        try { entity.setConfiguration(mapper.writeValueAsString(snapshot)); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Cannot encode recipe option snapshot", ex); }
        configurations.saveAndFlush(entity);
    }

    public Snapshot load(UUID tenant, UUID recipeId) {
        return configurations.findByTenantIdAndRecipeId(tenant, recipeId).map(entity -> {
            try { return mapper.readValue(entity.getConfiguration(), Snapshot.class); }
            catch (JsonProcessingException ex) { throw new IllegalStateException("Invalid persisted recipe option snapshot", ex); }
        }).orElse(new Snapshot(List.of(), List.of()));
    }

    public void validateCatalog(Owner owner) {
        var ids = new HashSet<UUID>();
        var toppingIds = new HashSet<UUID>();
        var groups = new HashSet<UUID>();
        for (var group : owner.optionGroups()) {
            if (group == null || group.optionGroupId() == null || !groups.add(group.optionGroupId())
                    || group.selectionType() == null || !Set.of("SINGLE", "MULTI").contains(group.selectionType()) || group.minSelect() < 0
                    || group.maxSelect() < group.minSelect() || group.options() == null
                    || group.minSelect() > maximum(group) || (group.required() && maximum(group) < 1))
                throw new ServiceUnavailableException("Invalid Catalog option group");
            for (var item : group.options()) {
                if (item == null || item.optionItemId() == null || !ids.add(item.optionItemId()))
                    throw new ServiceUnavailableException("Invalid Catalog option identity");
                if (item.topping()) toppingIds.add(item.optionItemId());
            }
        }
        if (owner.allowedOptionItemIds().size() != toppingIds.size()
                || !toppingIds.equals(new HashSet<>(owner.allowedOptionItemIds())))
            throw new ServiceUnavailableException("Incomplete Catalog option group metadata");
    }

    public Set<UUID> validateSelection(Owner owner, List<UUID> selected) {
        validateCatalog(owner);
        var allowed = owner.optionGroups().stream().flatMap(group -> group.options().stream())
                .map(Option::optionItemId).collect(Collectors.toSet());
        if (!allowed.containsAll(selected)) throw invalid("Tùy chọn không thuộc món hoặc đã ẩn");
        validateCounts(owner.optionGroups(), new HashSet<>(selected));
        var toppings = new HashSet<>(owner.allowedOptionItemIds());
        owner.optionGroups().forEach(group -> group.options().stream().filter(Option::topping)
                .forEach(option -> toppings.add(option.optionItemId())));
        return toppings;
    }

    public Adjustment adjust(Snapshot snapshot, Owner current, List<UUID> selected) {
        var selectedSet = new HashSet<>(selected);
        validateCounts(snapshot.groups(), selectedSet);
        var policies = snapshot.policies().stream().collect(Collectors.toMap(OptionGroupPolicy::optionGroupId, Function.identity()));
        var quantities = new HashMap<UUID, BigDecimal>();
        var missing = new ArrayList<UUID>();
        for (var group : current.optionGroups()) {
            for (var option : group.options()) {
                if (selectedSet.contains(option.optionItemId()) && snapshot.groups().stream().flatMap(g -> g.options().stream())
                        .anyMatch(old -> old.optionItemId().equals(option.optionItemId()) && old.topping() != option.topping()))
                    throw invalid("Loại tùy chọn đã thay đổi; cần phát hành lại công thức");
                if (!selectedSet.contains(option.optionItemId()) || option.topping()) continue;
                var policy = policies.get(group.optionGroupId());
                // Even DISPLAY_ONLY must not silently cover options introduced after this version.
                boolean known = snapshot.groups().stream().filter(g -> g.optionGroupId().equals(group.optionGroupId()))
                        .flatMap(g -> g.options().stream()).anyMatch(o -> o.optionItemId().equals(option.optionItemId()) && !o.topping());
                if (!known || policy == null) { missing.add(option.optionItemId()); continue; }
                if (policy.impact() == OptionImpact.DISPLAY_ONLY) continue;
                var rule = policy.options().stream().filter(r -> r.optionItemId().equals(option.optionItemId())).findFirst();
                if (rule.isEmpty()) { missing.add(option.optionItemId()); continue; }
                for (var replacement : rule.get().replacements()) {
                    if (quantities.putIfAbsent(replacement.ingredientId(), replacement.quantity()) != null)
                        throw invalid("Xung đột điều chỉnh nguyên liệu; cần kiểm tra phiên bản công thức");
                }
            }
        }
        return new Adjustment(quantities, missing);
    }

    private void validateCounts(List<OptionGroup> groups, Set<UUID> selected) {
        for (var group : groups) {
            long count = group.options().stream().filter(item -> selected.contains(item.optionItemId())).count();
            if (count == 0 && !group.required()) continue;
            int minimum = Math.max(group.minSelect(), group.required() ? 1 : 0);
            if (count < minimum || count > maximum(group)) throw invalid("Lựa chọn không đáp ứng số lượng của nhóm tùy chọn");
        }
    }
    private int maximum(OptionGroup group) { return "SINGLE".equals(group.selectionType()) ? Math.min(1, group.maxSelect()) : group.maxSelect(); }
    private BadRequestException invalid(String message) { return new BadRequestException(message); }
}
