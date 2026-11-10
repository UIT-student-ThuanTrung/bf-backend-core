package com.bf.recipe.versioned;

import com.bf.common.exception.*;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.recipe.client.InventoryIntegrationClient;
import com.bf.recipe.exception.DuplicateRecipeItemException;
import com.bf.recipe.uom.UnitConversionEngine;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.*;
import java.time.Instant;
import java.util.*;
import static com.bf.recipe.versioned.RecipeApi.*;

@Service @RequiredArgsConstructor
public class VersionedRecipeService {
    private final VersionedRecipeRepository recipes;
    private final RecipeLineRepository lines;
    private final RecipeOwnerClient catalog;
    private final InventoryIntegrationClient inventory;
    private final UnitConversionEngine units;
    private final PlatformTransactionManager transactionManager;
    private final Validator validator;
    private final RecipeOptionService options;
    private final ProductionRecipeGraph productionGraph;

    public RecipeResponse publish(RecipeOwnerType type, UUID ownerId, PublishRequest request) {
        UUID tenant = TenantContextHolder.requireTenantId();
        if (request == null || !validator.validate(request).isEmpty()) throw new BadRequestException("Công thức không hợp lệ");
        var owner = type == RecipeOwnerType.INGREDIENT ? productionOwner(ownerId, request) : catalog.get(type, ownerId);
        if (!owner.active()) throw new BadRequestException("Size/Topping đã ẩn");
        Set<UUID> seen = new HashSet<>();
        UUID recipeId = UUID.randomUUID();
        var prepared = new ArrayList<RecipeLine>();
        // External I/O is completed before the database transaction starts.
        for (var item : request.lines()) {
            if (!seen.add(item.ingredientId())) throw new DuplicateRecipeItemException("Trùng nguyên liệu trong công thức");
            var material = inventory.getRawMaterialByIdOrThrow(item.ingredientId());
            if (!material.isActive()) throw new BadRequestException("Nguyên liệu đã ẩn");
            var conversion = units.calculateConversionFactor(material.unit(), item.unit(), item.customFactor());
            if (conversion.conversionFactor().signum() <= 0 || conversion.conversionFactor().precision() > 12)
                throw new BadRequestException("Hệ số quy đổi vượt độ chính xác lưu trữ");
            var line = new RecipeLine();
            line.setTenantId(tenant);
            line.setRecipeLineId(UUID.randomUUID());
            line.setRecipeId(recipeId);
            line.setIngredientId(item.ingredientId());
            line.setIngredientKind(material.kind()==null?"RAW":material.kind());
            line.setQuantity(item.quantity().setScale(3, RoundingMode.UNNECESSARY));
            line.setUnit(conversion.recipeUnit());
            line.setWastePct(item.wastePct().setScale(2, RoundingMode.UNNECESSARY));
            line.setStockUnit(material.unit());
            line.setConversionFactor(conversion.conversionFactor().setScale(4, RoundingMode.UNNECESSARY));
            prepared.add(line);
        }
        var optionSnapshot = options.prepare(type, owner, request.optionPolicies(), prepared);
        var recipe = new Recipe();
        recipe.setTenantId(tenant);
        recipe.setRecipeId(recipeId);
        recipe.setOwnerType(type);
        recipe.setOwnerId(ownerId);
        recipe.setEffectiveFrom(request.effectiveFrom() == null ? Instant.now() : request.effectiveFrom());
        recipe.setStatus("ACTIVE");
        if(type==RecipeOwnerType.INGREDIENT) {
            recipe.setOutputQuantity(request.outputQuantity()); recipe.setOutputUnit(request.outputUnit());
        } else if(request.outputQuantity()!=null || request.outputUnit()!=null)
            throw new BadRequestException("Output yield is only valid for production recipes");
        try {
            return new TransactionTemplate(transactionManager).execute(tx -> {
                if(type==RecipeOwnerType.INGREDIENT) productionGraph.lockAndValidate(tenant,ownerId,prepared,recipe.getEffectiveFrom());
                int previous = recipes.findFirstByTenantIdAndOwnerTypeAndOwnerIdOrderByVersionDesc(tenant, type, ownerId)
                        .map(Recipe::getVersion).orElse(0);
                recipe.setVersion(Math.addExact(previous, 1));
                // The unique owner/version key rejects concurrent publishes without overwriting history.
                recipes.saveAndFlush(recipe);
                lines.saveAllAndFlush(prepared);
                options.save(tenant, recipeId, optionSnapshot);
                return response(recipe, prepared);
            });
        } catch (DataIntegrityViolationException ex) {
            throw new DuplicateResourceException("Công thức đã thay đổi đồng thời; tải lại và thử lưu lại");
        }
    }

    public RecipeResponse current(RecipeOwnerType type, UUID ownerId, Instant at) {
        UUID tenant = TenantContextHolder.requireTenantId();
        var recipe = effective(tenant, type, ownerId, at == null ? Instant.now() : at)
                .orElseThrow(() -> new ResourceNotFoundException("Chưa có công thức có hiệu lực"));
        return response(recipe, lines.findByTenantIdAndRecipeIdOrderByIngredientId(tenant, recipe.getRecipeId()));
    }

    public List<RecipeResponse> history(RecipeOwnerType type, UUID ownerId) {
        UUID tenant = TenantContextHolder.requireTenantId();
        return recipes.findByTenantIdAndOwnerTypeAndOwnerIdOrderByVersionDesc(tenant, type, ownerId).stream()
                .map(recipe -> response(recipe, lines.findByTenantIdAndRecipeIdOrderByIngredientId(tenant, recipe.getRecipeId())))
                .toList();
    }

    public PreviewResponse preview(UUID variantId, BigDecimal quantity, List<UUID> optionItemIds, Instant at) {
        UUID tenant = TenantContextHolder.requireTenantId();
        if (quantity == null || quantity.signum() <= 0) throw new BadRequestException("Số lượng phải lớn hơn 0");
        var selected = optionItemIds == null ? List.<UUID>of() : optionItemIds;
        if (selected.stream().anyMatch(Objects::isNull) || new HashSet<>(selected).size() != selected.size()) {
            throw new BadRequestException("Tùy chọn không hợp lệ hoặc trùng lặp");
        }
        var variant = catalog.get(RecipeOwnerType.PRODUCT_VARIANT, variantId);
        if (!variant.active()) throw new BadRequestException("Size đã ẩn");
        var toppingIds = options.validateSelection(variant, selected);
        for (UUID id : selected) {
            if (toppingIds.contains(id) && !catalog.get(RecipeOwnerType.OPTION_ITEM, id).active())
                throw new BadRequestException("Topping đã ẩn");
        }
        Instant time = at == null ? Instant.now() : at;
        var references = new ArrayList<RecipeReference>();
        var warnings = new ArrayList<Warning>();
        // Aggregate at high precision in stock units; round only once per ingredient at the boundary.
        record Key(UUID ingredientId, String stockUnit) {}
        var totals = new LinkedHashMap<Key, BigDecimal>();
        record OwnerKey(RecipeOwnerType type, UUID id) {}
        var owners = new ArrayList<OwnerKey>();
        owners.add(new OwnerKey(RecipeOwnerType.PRODUCT_VARIANT, variantId));
        for (UUID id : selected) if (toppingIds.contains(id)) owners.add(new OwnerKey(RecipeOwnerType.OPTION_ITEM, id));
        owners.forEach(owner -> {
            UUID id = owner.id();
            RecipeOwnerType type = owner.type();
            var found = effective(tenant, type, id, time);
            if (found.isEmpty()) {
                warnings.add(new Warning(type, id, "chưa trừ kho"));
                return;
            }
            var recipe = found.get();
            Map<UUID, BigDecimal> replacements = Map.of();
            if (type == RecipeOwnerType.PRODUCT_VARIANT) {
                var adjustment = options.adjust(options.load(tenant, recipe.getRecipeId()), variant, selected);
                for (UUID optionId : adjustment.unconfigured())
                    warnings.add(new Warning(RecipeOwnerType.OPTION_ITEM, optionId, "chưa cấu hình định lượng tùy chọn; chưa trừ kho công thức nền"));
                if (!adjustment.unconfigured().isEmpty()) return;
                replacements = adjustment.quantities();
            }
            references.add(new RecipeReference(recipe.getRecipeId(), type, id, recipe.getVersion()));
            for (var line : lines.findByTenantIdAndRecipeIdOrderByIngredientId(tenant, recipe.getRecipeId())) {
                var effectiveQuantity = replacements.getOrDefault(line.getIngredientId(), line.getQuantity());
                if (effectiveQuantity.signum() == 0) continue;
                var amount = effectiveQuantity.multiply(quantity)
                        .multiply(BigDecimal.ONE.add(line.getWastePct().movePointLeft(2)))
                        .divide(line.getConversionFactor(), 16, RoundingMode.HALF_UP);
                totals.merge(new Key(line.getIngredientId(), line.getStockUnit()), amount, BigDecimal::add);
            }
        });
        // Different historical stock units for one ingredient cannot safely be combined.
        var stockUnits = new HashMap<UUID, String>();
        totals.keySet().forEach(key -> {
            var previous = stockUnits.putIfAbsent(key.ingredientId(), key.stockUnit());
            if (previous != null && !previous.equals(key.stockUnit()))
                throw new BadRequestException("Các phiên bản có đơn vị kho khác nhau; cần đối soát công thức");
        });
        var deductions = totals.entrySet().stream().map(entry -> new Deduction(entry.getKey().ingredientId(),
                entry.getValue().setScale(4, RoundingMode.HALF_UP), entry.getKey().stockUnit())).toList();
        return new PreviewResponse(time, references, deductions, warnings);
    }

    private Optional<Recipe> effective(UUID tenant, RecipeOwnerType type, UUID ownerId, Instant at) {
        return recipes.findFirstByTenantIdAndOwnerTypeAndOwnerIdAndStatusAndEffectiveFromLessThanEqualOrderByEffectiveFromDescVersionDesc(
                tenant, type, ownerId, "ACTIVE", at);
    }

    private RecipeResponse response(Recipe recipe, List<RecipeLine> items) {
        return new RecipeResponse(recipe.getRecipeId(), recipe.getOwnerType(), recipe.getOwnerId(), recipe.getVersion(),
                recipe.getEffectiveFrom(), recipe.getStatus(), items.stream().map(line -> new LineResponse(line.getIngredientId(),
                line.getQuantity(), line.getUnit(), line.getWastePct(), line.getStockUnit(), line.getConversionFactor())).toList(),
                options.load(recipe.getTenantId(), recipe.getRecipeId()).policies(), recipe.getOutputQuantity(), recipe.getOutputUnit());
    }
    private RecipeOwnerClient.Owner productionOwner(UUID id, PublishRequest request) {
        var ingredient=inventory.getRawMaterialByIdOrThrow(id);
        if(!"SEMI_FINISHED".equals(ingredient.kind()) || request.outputQuantity()==null || request.outputUnit()==null
                || !ingredient.unit().equals(request.outputUnit())) throw new BadRequestException("Production requires semi-finished owner and positive yield in its base unit");
        return new RecipeOwnerClient.Owner(RecipeOwnerType.INGREDIENT,id,null,ingredient.isActive(),List.of());
    }
    public RecipeResponse production(UUID recipeId) {
        UUID tenant=TenantContextHolder.requireTenantId();
        var recipe=recipes.findByTenantIdAndRecipeId(tenant,recipeId).filter(r->r.getOwnerType()==RecipeOwnerType.INGREDIENT)
                .orElseThrow(()->new ResourceNotFoundException("Production recipe not found"));
        var items=lines.findByTenantIdAndRecipeIdOrderByIngredientId(tenant,recipeId);
        productionGraph.validate(tenant,recipe.getOwnerId(),items,Instant.now());
        return response(recipe,items);
    }
}
