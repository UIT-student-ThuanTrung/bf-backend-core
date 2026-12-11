package com.bf.catalog.service;

import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.repository.OptionItemRepository;
import com.bf.catalog.repository.ProductOptionGroupRepository;
import com.bf.catalog.repository.ProductVariantRepository;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/** Materializes the tenant-scoped Recipe owner graph inside the application transaction. */
@Service
@RequiredArgsConstructor
public class RecipeOwnerQueryService {
    private final ProductVariantRepository variants;
    private final OptionItemRepository options;
    private final ProductOptionGroupRepository groups;

    public enum OwnerType {
        PRODUCT_VARIANT,
        OPTION_ITEM
    }

    public record Option(UUID optionItemId, boolean topping) {}

    public record Group(
            UUID optionGroupId,
            String selectionType,
            int minSelect,
            int maxSelect,
            boolean required,
            List<Option> options) {
        public Group {
            options = List.copyOf(options);
        }
    }

    public record Owner(
            OwnerType ownerType,
            UUID ownerId,
            UUID productId,
            boolean active,
            List<UUID> allowedOptionItemIds,
            List<Group> optionGroups) {
        public Owner {
            allowedOptionItemIds = List.copyOf(allowedOptionItemIds);
            optionGroups = List.copyOf(optionGroups);
        }
    }

    @Transactional(readOnly = true)
    public Owner get(OwnerType ownerType, UUID ownerId) {
        UUID tenant = TenantContextHolder.requireTenantId();
        if (ownerType == OwnerType.PRODUCT_VARIANT) {
            var variant =
                    variants.findByIdAndTenantId(ownerId, tenant)
                            .orElseThrow(() -> new ResourceNotFoundException("Size không tồn tại"));
            var product = variant.getProduct();
            if (!tenant.equals(product.getTenantId())) {
                throw new ResourceNotFoundException("Món không tồn tại");
            }
            var definitions =
                    groups.findScopedOwnerGroups(tenant, product.getId()).stream()
                            .filter(
                                    link ->
                                            tenant.equals(link.getOptionGroup().getTenantId())
                                                    && link.getOptionGroup().isActive())
                            .map(
                                    link -> {
                                        var group = link.getOptionGroup();
                                        var items =
                                                group.getItems().stream()
                                                        .filter(
                                                                item ->
                                                                        tenant.equals(
                                                                                        item
                                                                                                .getTenantId())
                                                                                && item.isActive())
                                                        .map(
                                                                item ->
                                                                        new Option(
                                                                                item.getId(),
                                                                                item.isTopping()))
                                                        .toList();
                                        return new Group(
                                                group.getId(),
                                                group.getSelectionType(),
                                                group.getMinSelect(),
                                                group.getMaxSelect(),
                                                group.isRequired(),
                                                items);
                                    })
                            .toList();
            var allowed =
                    definitions.stream()
                            .flatMap(group -> group.options().stream())
                            .filter(Option::topping)
                            .map(Option::optionItemId)
                            .distinct()
                            .toList();
            return new Owner(
                    ownerType,
                    ownerId,
                    product.getId(),
                    variant.isActive() && product.getStatus() != ProductStatus.INACTIVE,
                    allowed,
                    definitions);
        }
        var item =
                options.findByIdAndTenantId(ownerId, tenant)
                        .filter(
                                option ->
                                        option.isTopping()
                                                && tenant.equals(
                                                        option.getOptionGroup().getTenantId()))
                        .orElseThrow(() -> new ResourceNotFoundException("Topping không tồn tại"));
        return new Owner(
                ownerType,
                ownerId,
                null,
                item.isActive() && item.getOptionGroup().isActive(),
                List.of(),
                List.of());
    }
}
