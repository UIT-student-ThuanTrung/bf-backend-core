package com.bf.catalog.controller;

import com.bf.catalog.repository.*;
import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.UUID;

/** Tenant-scoped identities used by Recipe; never accepts a product ID as a size ID. */
@RestController
@RequestMapping("/api/v1/products/recipe-owners")
@RequiredArgsConstructor
public class RecipeOwnerController {
    private final ProductVariantRepository variants;
    private final OptionItemRepository options;
    private final ProductOptionGroupRepository groups;

    public enum OwnerType { PRODUCT_VARIANT, OPTION_ITEM }
    public record OptionDefinition(UUID optionItemId, boolean topping) {}
    public record OptionGroupDefinition(UUID optionGroupId, String selectionType, int minSelect,
            int maxSelect, boolean required, List<OptionDefinition> options) {}
    public record RecipeOwnerResponse(OwnerType ownerType, UUID ownerId, UUID productId,
            boolean active, List<UUID> allowedOptionItemIds, List<OptionGroupDefinition> optionGroups) {}

    @GetMapping("/{ownerType}/{ownerId}")
    @Operation(summary = "Xác thực Size hoặc Topping sở hữu công thức (UC-07)")
    @Transactional(readOnly = true)
    public ApiResponse<RecipeOwnerResponse> get(@PathVariable OwnerType ownerType, @PathVariable UUID ownerId) {
        UUID tenant = TenantContextHolder.requireTenantId();
        if (ownerType == OwnerType.PRODUCT_VARIANT) {
            var variant = variants.findByIdAndTenantId(ownerId, tenant)
                    .orElseThrow(() -> new ResourceNotFoundException("Size không tồn tại"));
            var product = variant.getProduct();
            if (!tenant.equals(product.getTenantId())) throw new ResourceNotFoundException("Món không tồn tại");
            var definitions = groups.findByTenantIdAndProductId(tenant, product.getId()).stream()
                    .filter(link -> tenant.equals(link.getOptionGroup().getTenantId()) && link.getOptionGroup().isActive())
                    .map(link -> {
                        var group = link.getOptionGroup();
                        var items = group.getItems().stream().filter(item -> tenant.equals(item.getTenantId()) && item.isActive())
                                .map(item -> new OptionDefinition(item.getId(), item.isTopping())).toList();
                        return new OptionGroupDefinition(group.getId(), group.getSelectionType(), group.getMinSelect(),
                                group.getMaxSelect(), group.isRequired(), items);
                    }).toList();
            var allowed = definitions.stream().flatMap(group -> group.options().stream())
                    .filter(OptionDefinition::topping).map(OptionDefinition::optionItemId).distinct().toList();
            return ApiResponse.success(new RecipeOwnerResponse(ownerType, ownerId, product.getId(),
                    variant.isActive() && product.getStatus() != com.bf.catalog.entity.enums.ProductStatus.INACTIVE, allowed, definitions));
        }
        var item = options.findByIdAndTenantId(ownerId, tenant)
                .filter(option -> option.isTopping() && tenant.equals(option.getOptionGroup().getTenantId()))
                .orElseThrow(() -> new ResourceNotFoundException("Topping không tồn tại"));
        return ApiResponse.success(new RecipeOwnerResponse(ownerType, ownerId, null,
                item.isActive() && item.getOptionGroup().isActive(), List.of(), List.of()));
    }
}
