package com.bf.catalog.service;

import static com.bf.catalog.service.RecipeOwnerQueryService.OwnerType.OPTION_ITEM;
import static com.bf.catalog.service.RecipeOwnerQueryService.OwnerType.PRODUCT_VARIANT;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bf.catalog.entity.OptionGroup;
import com.bf.catalog.entity.OptionItem;
import com.bf.catalog.entity.Product;
import com.bf.catalog.entity.ProductOptionGroup;
import com.bf.catalog.entity.ProductVariant;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.repository.OptionItemRepository;
import com.bf.catalog.repository.ProductOptionGroupRepository;
import com.bf.catalog.repository.ProductVariantRepository;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

class RecipeOwnerQueryServiceTest {
    private final ProductVariantRepository variants = mock(ProductVariantRepository.class);
    private final OptionItemRepository options = mock(OptionItemRepository.class);
    private final ProductOptionGroupRepository groups = mock(ProductOptionGroupRepository.class);
    private final RecipeOwnerQueryService query =
            new RecipeOwnerQueryService(variants, options, groups);
    private final UUID tenant = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();

    @AfterEach
    void clearScope() {
        TenantContextHolder.clear();
    }

    @Test
    void missingTenantFailsBeforeRepositoryAccess() {
        TenantContextHolder.clear();
        assertThatThrownBy(() -> query.get(PRODUCT_VARIANT, id))
                .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(variants, options, groups);
    }

    @Test
    void variantWithForeignProductIsRejectedBeforeGroupQuery() {
        TenantContextHolder.setTenantId(tenant);
        var product = Product.builder().id(UUID.randomUUID()).tenantId(UUID.randomUUID()).build();
        when(variants.findByIdAndTenantId(id, tenant))
                .thenReturn(
                        Optional.of(
                                ProductVariant.builder()
                                        .id(id)
                                        .product(product)
                                        .isActive(true)
                                        .build()));
        assertThatThrownBy(() -> query.get(PRODUCT_VARIANT, id))
                .isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(groups, options);
    }

    @Test
    void foreignAndHiddenGroupsAndItemsNeverEnterTheResult() {
        TenantContextHolder.setTenantId(tenant);
        var product =
                Product.builder()
                        .id(UUID.randomUUID())
                        .tenantId(tenant)
                        .status(ProductStatus.ACTIVE)
                        .build();
        when(variants.findByIdAndTenantId(id, tenant))
                .thenReturn(
                        Optional.of(
                                ProductVariant.builder()
                                        .id(id)
                                        .product(product)
                                        .isActive(true)
                                        .build()));
        var group =
                OptionGroup.builder().id(UUID.randomUUID()).tenantId(tenant).isActive(true).build();
        var topping =
                OptionItem.builder()
                        .id(UUID.randomUUID())
                        .tenantId(tenant)
                        .isActive(true)
                        .isTopping(true)
                        .build();
        var plain =
                OptionItem.builder().id(UUID.randomUUID()).tenantId(tenant).isActive(true).build();
        var hidden =
                OptionItem.builder()
                        .id(UUID.randomUUID())
                        .tenantId(tenant)
                        .isActive(false)
                        .isTopping(true)
                        .build();
        var foreign =
                OptionItem.builder()
                        .id(UUID.randomUUID())
                        .tenantId(UUID.randomUUID())
                        .isActive(true)
                        .isTopping(true)
                        .build();
        group.getItems().addAll(List.of(topping, plain, hidden, foreign));
        var foreignGroup =
                OptionGroup.builder()
                        .id(UUID.randomUUID())
                        .tenantId(UUID.randomUUID())
                        .isActive(true)
                        .build();
        var hiddenGroup =
                OptionGroup.builder()
                        .id(UUID.randomUUID())
                        .tenantId(tenant)
                        .isActive(false)
                        .build();
        when(groups.findScopedOwnerGroups(tenant, product.getId()))
                .thenReturn(
                        List.of(
                                ProductOptionGroup.builder().optionGroup(group).build(),
                                ProductOptionGroup.builder().optionGroup(foreignGroup).build(),
                                ProductOptionGroup.builder().optionGroup(hiddenGroup).build()));
        var result = query.get(PRODUCT_VARIANT, id);
        assertThat(result.allowedOptionItemIds()).containsExactly(topping.getId());
        assertThat(result.optionGroups()).hasSize(1);
        assertThat(result.optionGroups().getFirst().options())
                .extracting(RecipeOwnerQueryService.Option::optionItemId)
                .containsExactly(topping.getId(), plain.getId());
        assertThatThrownBy(() -> result.optionGroups().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> result.optionGroups().getFirst().options().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        verifyNoInteractions(options);
    }

    @Test
    void missingVariantRetainsNotFoundOutcome() {
        TenantContextHolder.setTenantId(tenant);
        when(variants.findByIdAndTenantId(id, tenant)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> query.get(PRODUCT_VARIANT, id))
                .isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(groups, options);
    }

    @Test
    void nonToppingAndForeignGroupCannotBeOptionOwners() {
        TenantContextHolder.setTenantId(tenant);
        var group = OptionGroup.builder().tenantId(tenant).isActive(true).build();
        var item =
                OptionItem.builder()
                        .id(id)
                        .tenantId(tenant)
                        .optionGroup(group)
                        .isActive(true)
                        .build();
        when(options.findByIdAndTenantId(id, tenant)).thenReturn(Optional.of(item));
        assertThatThrownBy(() -> query.get(OPTION_ITEM, id))
                .isInstanceOf(ResourceNotFoundException.class);
        item.setTopping(true);
        group.setTenantId(UUID.randomUUID());
        assertThatThrownBy(() -> query.get(OPTION_ITEM, id))
                .isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(variants, groups);
    }

    @Test
    void inactiveToppingReturnsAnInactiveOwnerWithEmptyMetadata() {
        TenantContextHolder.setTenantId(tenant);
        var group = OptionGroup.builder().tenantId(tenant).isActive(true).build();
        var item =
                OptionItem.builder()
                        .id(id)
                        .tenantId(tenant)
                        .optionGroup(group)
                        .isActive(false)
                        .isTopping(true)
                        .build();
        when(options.findByIdAndTenantId(id, tenant)).thenReturn(Optional.of(item));
        var result = query.get(OPTION_ITEM, id);
        assertThat(result.active()).isFalse();
        assertThat(result.productId()).isNull();
        assertThat(result.allowedOptionItemIds()).isEmpty();
        assertThat(result.optionGroups()).isEmpty();
    }
}
