package com.bf.catalog.service;

import com.bf.catalog.entity.Product;
import com.bf.catalog.entity.ProductBranchSetting;
import com.bf.catalog.entity.ProductVariant;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.repository.ProductBranchSettingRepository;
import com.bf.catalog.repository.ProductRepository;
import com.bf.catalog.repository.ProductVariantRepository;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.BranchSecurityResolver;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class BranchMenuService {
    private final PriceActivity priceActivity;
    private final ProductRepository products;
    private final ProductBranchSettingRepository settings;
    private final ProductVariantRepository variants;

    public record Update(Boolean available, @PositiveOrZero @Digits(integer = 12, fraction = 0) BigDecimal priceOverride) {}

    public record Variant(UUID variantId, String variantName, BigDecimal basePrice, BigDecimal effectivePrice) {}

    public record Item(UUID productId, String productName, boolean available, Boolean availabilityOverride,
                       BigDecimal priceOverride, List<Variant> variants) {}

    public record Menu(UUID tenantId, UUID branchId, List<Item> products) {}

    @Transactional(readOnly = true)
    public Menu menu() {
        var tenant = TenantContextHolder.requireTenantId();
        var branch = BranchSecurityResolver.resolveBranchId(null);
        var dishes = products.findAll((root, query, cb) -> cb.and(
                cb.equal(root.get("tenantId"), tenant), cb.isFalse(root.get("isTopping"))));
        var ids = dishes.stream().map(Product::getId).toList();
        if (ids.isEmpty()) {
            return new Menu(tenant, branch, List.of());
        }
        var configured = settings.findByTenantIdAndBranchIdAndProductIdIn(tenant, branch, ids).stream()
                .collect(Collectors.toMap(row -> row.getProduct().getId(), Function.identity()));
        var sizes = variants.findByProductIdInOrderBySortOrderAsc(ids).stream()
                .collect(Collectors.groupingBy(row -> row.getProduct().getId()));
        var rows = dishes.stream().sorted(Comparator.comparing(Product::getProductName).thenComparing(Product::getId))
                .map(dish -> item(dish, configured.get(dish.getId()), sizes.getOrDefault(dish.getId(), List.of())))
                .toList();
        return new Menu(tenant, branch, rows);
    }

    @Transactional
    public Item set(UUID productId, Update input) {
        var tenant = TenantContextHolder.requireTenantId();
        var branch = BranchSecurityResolver.resolveBranchId(null);
        var dish = products.findByIdAndTenantId(productId, tenant).filter(product -> !product.getIsTopping())
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        priceActivity.prepare();
        settings.saveMenuOverride(tenant, branch, productId, input.available(), input.priceOverride());
        var setting = settings.findByTenantIdAndBranchIdAndProductId(tenant, branch, productId).orElseThrow();
        return item(dish, setting, variants.findByProductIdOrderBySortOrderAsc(productId));
    }

    private static Item item(Product dish, ProductBranchSetting setting, List<ProductVariant> variants) {
        var override = setting == null ? null : setting.getMenuPrice();
        return new Item(dish.getId(), dish.getProductName(),
                dish.getStatus() == ProductStatus.ACTIVE && (setting == null || setting.allowsSale()),
                setting == null ? null : setting.getMenuAvailable(), override,
                variants.stream().filter(ProductVariant::isActive).map(size -> new Variant(size.getId(), size.getSizeName(),
                        size.getBasePrice(), override == null ? size.getBasePrice() : override)).toList());
    }
}
