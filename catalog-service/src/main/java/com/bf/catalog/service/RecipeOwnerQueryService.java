package com.bf.catalog.service;

import com.bf.catalog.dto.response.OptionDefinition;
import com.bf.catalog.dto.response.OptionGroupDefinition;
import com.bf.catalog.dto.response.RecipeOwnerResponse;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.entity.enums.RecipeOwnerType;
import com.bf.catalog.repository.OptionItemRepository;
import com.bf.catalog.repository.ProductOptionGroupRepository;
import com.bf.catalog.repository.ProductVariantRepository;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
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

    /** Public display metadata only; internal reference records retain their exact wire shape. */
    @Transactional(readOnly = true)
    public RecipeOwnerResponse presentation(OwnerType type, UUID ownerId) {
        var owner = get(type, ownerId);
        var definitions = new ArrayList<OptionGroupDefinition>();
        if (type == OwnerType.PRODUCT_VARIANT) {
            UUID tenant = TenantContextHolder.requireTenantId();
            var linked = groups.findScopedOwnerGroups(tenant, owner.productId());
            for (var group : owner.optionGroups()) {
                var entity =
                        linked.stream()
                                .map(link -> link.getOptionGroup())
                                .filter(
                                        candidate ->
                                                tenant.equals(candidate.getTenantId())
                                                        && candidate.isActive()
                                                        && group.optionGroupId()
                                                                .equals(candidate.getId()))
                                .findFirst()
                                .orElseThrow(
                                        () ->
                                                new ResourceNotFoundException(
                                                        "Nhóm tùy chọn đã thay đổi; tải lại"));
                var items = new ArrayList<OptionDefinition>();
                for (var option : group.options()) {
                    var item =
                            entity.getItems().stream()
                                    .filter(
                                            candidate ->
                                                    tenant.equals(candidate.getTenantId())
                                                            && candidate.isActive()
                                                            && option.optionItemId()
                                                                    .equals(candidate.getId()))
                                    .findFirst()
                                    .orElseThrow(
                                            () ->
                                                    new ResourceNotFoundException(
                                                            "Tùy chọn đã thay đổi; tải lại"));
                    items.add(
                            new OptionDefinition(
                                    option.optionItemId(),
                                    option.topping(),
                                    item.getItemCode(),
                                    item.getItemName()));
                }
                definitions.add(
                        new OptionGroupDefinition(
                                group.optionGroupId(),
                                group.selectionType(),
                                group.minSelect(),
                                group.maxSelect(),
                                group.required(),
                                List.copyOf(items),
                                entity.getGroupCode(),
                                entity.getGroupName()));
            }
        }
        return new RecipeOwnerResponse(
                RecipeOwnerType.valueOf(type.name()),
                owner.ownerId(),
                owner.productId(),
                owner.active(),
                owner.allowedOptionItemIds(),
                List.copyOf(definitions));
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
